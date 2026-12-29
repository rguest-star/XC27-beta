//! Login Hugging Face: OAuth resmi untuk aplikasi publik, dengan pendaftaran otomatis dan PKCE.
//! Acuan: https://huggingface.co/docs/hub/oauth
use crate::chatgpt::{keep, post, text};
use crate::oauth::{self, page, random, request_target};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64, Engine};
use ring::digest;
use serde_json::{json, Value};
use std::net::TcpListener;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant};
use url::Url;

pub const SITE: &str = "https://huggingface.co";
const NAME: &str = "Hugging Face";

pub struct Login { listener: TcpListener, verifier: String, state: String, redirect: String, client: String, site: String, id: u64, pub url: String }

const DEVICE: &str = "urn:ietf:params:oauth:grant-type:device_code";
const SCOPE: &str = "openid profile inference-api";

fn register(site: &str, grants: &[&str]) -> Result<String, String> {
    // Untuk alamat loopback, port boleh berbeda dari yang didaftarkan.
    let r = crate::agent::client().post(&format!("{site}/oauth/register")).send_json(json!({
        "client_name": "XC27", "redirect_uris": ["http://127.0.0.1/callback"], "token_endpoint_auth_method": "none",
        "grant_types": grants, "response_types": ["code"], "scope": SCOPE}));
    match r {
        Ok(r) => text(&r.into_json().unwrap_or_default(), "client_id").ok_or("Hugging Face tidak memberi identitas aplikasi.".into()),
        Err(ureq::Error::Status(c, _)) => Err(format!("Pendaftaran otomatis di Hugging Face ditolak ({c}).")),
        Err(e) => Err(format!("Tidak bisa menghubungi Hugging Face: {e}")),
    }
}

impl Login {
    /// `saved`: {"client_id"} dari pendaftaran sebelumnya, atau {}. Menghubungi jaringan bila perlu mendaftar.
    pub fn start(saved: &Value) -> Result<Self, String> { Self::start_at(SITE, saved) }

    fn start_at(site: &str, saved: &Value) -> Result<Self, String> {
        let io = |e: std::io::Error| format!("Tidak bisa membuka penangkap login: {e}");
        let client = match text(saved, "client_id") { Some(c) => c, None => register(site, &["authorization_code", "refresh_token"])? };
        let (listener, id) = oauth::take_port(0).map_err(io)?;
        listener.set_nonblocking(true).map_err(io)?;
        let redirect = format!("http://127.0.0.1:{}/callback", listener.local_addr().map_err(io)?.port());
        let (verifier, state) = (random()?, random()?);
        let challenge = B64.encode(digest::digest(&digest::SHA256, verifier.as_bytes()));
        let url = Url::parse_with_params(&format!("{site}/oauth/authorize"), &[("client_id", client.as_str()), ("redirect_uri", &redirect),
            ("response_type", "code"), ("scope", SCOPE), ("state", &state),
            ("code_challenge", &challenge), ("code_challenge_method", "S256")]).map_err(|e| e.to_string())?.to_string();
        Ok(Login { listener, verifier, state, redirect, client, site: site.into(), id, url })
    }

    pub fn wait(self) -> Result<Value, String> {
        let end = Instant::now() + Duration::from_secs(600);
        loop {
            if oauth::CURRENT.load(Ordering::SeqCst) != self.id { return Ok(json!({"cancelled": true})); }
            if Instant::now() > end { return Err("Login kedaluwarsa. Coba lagi.".into()); }
            let Ok((mut s, _)) = self.listener.accept() else { std::thread::sleep(Duration::from_millis(100)); continue };
            let q = request_target(&mut s).and_then(|t| Url::parse("http://127.0.0.1").ok()?.join(&t).ok());
            let get = |k: &str| q.as_ref().and_then(|u| u.query_pairs().find(|(n, _)| n == k).map(|(_, v)| v.into_owned()));
            if q.as_ref().map(|u| u.path()) != Some("/callback") || get("state").as_deref() != Some(&self.state) {
                page(&mut s, "404 Not Found", "Tidak ditemukan.");
                continue;
            }
            page(&mut s, "200 OK", if get("code").is_some() { oauth::DONE } else { oauth::REFUSED });
            drop(s);
            return match get("code") {
                Some(c) => self.finish(&c),
                None => Err(format!("Izin tidak diberikan di halaman Hugging Face ({}).", crate::agent::cut(&get("error").unwrap_or_default(), 100))),
            };
        }
    }

    fn finish(&self, code: &str) -> Result<Value, String> {
        let v = oauth::patient(self.id, || post(NAME, &format!("{}/oauth/token", self.site), &[("grant_type", "authorization_code"), ("client_id", &self.client),
            ("code", code), ("code_verifier", &self.verifier), ("redirect_uri", &self.redirect)]))?;
        let mut s = json!({"kind": "hf", "client_id": self.client});
        keep(&mut s, &v)?;
        Ok(json!({ "session": s }))
    }
}

/// Login dengan kode: kodenya diketik di browser mana pun, termasuk di perangkat lain.
pub struct Device { client: String, code: String, every: u64, end: Instant, site: String, id: u64, pub user_code: String, pub url: String }

impl Device {
    pub fn start(saved: &Value) -> Result<Self, String> { Self::start_at(SITE, saved) }

    fn start_at(site: &str, saved: &Value) -> Result<Self, String> {
        let ask = |c: &str| post(NAME, &format!("{site}/oauth/device"), &[("client_id", c), ("scope", SCOPE)]);
        let fresh = || register(site, &["authorization_code", "refresh_token", DEVICE]);
        // Pendaftaran lama mungkin belum mengizinkan login dengan kode; daftar ulang sekali.
        let (client, v) = match text(saved, "client_id").map(|c| (ask(&c), c)) {
            Some((Ok(v), c)) => (c, v),
            Some((Err(e), _)) if e.starts_with("Tidak bisa menghubungi") => return Err(e),
            _ => { let c = fresh()?; let v = ask(&c)?; (c, v) }
        };
        let (Some(code), Some(user_code)) = (text(&v, "device_code"), text(&v, "user_code")) else { return Err("Hugging Face tidak memberi kode login.".into()) };
        // Hanya buka alamat milik Hugging Face sendiri.
        let url = text(&v, "verification_uri").filter(|u| u.starts_with(&format!("{site}/"))).ok_or("Alamat login dari Hugging Face tidak dikenal.")?;
        Ok(Device { client, code, user_code, url, every: v["interval"].as_u64().unwrap_or(5).clamp(1, 60),
            end: Instant::now() + Duration::from_secs(v["expires_in"].as_u64().unwrap_or(600).min(1800)),
            site: site.into(), id: oauth::CURRENT.fetch_add(1, Ordering::SeqCst) + 1 })
    }

    pub fn wait(mut self) -> Result<Value, String> {
        loop {
            for _ in 0..self.every * 10 {
                if oauth::CURRENT.load(Ordering::SeqCst) != self.id { return Ok(json!({"cancelled": true})); }
                std::thread::sleep(Duration::from_millis(100));
            }
            if Instant::now() > self.end { return Err("Kode login kedaluwarsa. Coba lagi.".into()); }
            match post(NAME, &format!("{}/oauth/token", self.site), &[("grant_type", DEVICE), ("device_code", &self.code), ("client_id", &self.client)]) {
                Ok(v) => {
                    let mut s = json!({"kind": "hf", "client_id": self.client});
                    keep(&mut s, &v)?;
                    return Ok(json!({ "session": s }));
                }
                Err(e) if e.contains("authorization_pending") => {}
                Err(e) if e.contains("slow_down") => self.every += 5,
                Err(e) if e.contains("access_denied") => return Err("Login ditolak di halaman Hugging Face.".into()),
                Err(e) if e.contains("expired_token") => return Err("Kode login kedaluwarsa. Coba lagi.".into()),
                Err(e) if e.starts_with("Tidak bisa menghubungi") => {} // sinyal putus sebentar
                Err(e) => return Err(e),
            }
        }
    }
}

pub fn cancel() { oauth::CURRENT.fetch_add(1, Ordering::SeqCst); }

pub fn revoke(s: &Value) -> bool {
    let (Some(c), Some(t)) = (text(s, "client_id"), text(s, "refresh_token").or_else(|| text(s, "access_token"))) else { return false };
    crate::agent::client().post(&format!("{SITE}/oauth/revoke")).send_form(&[("token", &t), ("client_id", &c)]).is_ok()
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::HashMap;
    use std::io::{Read, Write};
    #[test] fn device_code() {
        let _one = oauth::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let srv = TcpListener::bind("127.0.0.1:0").unwrap();
        let site = format!("http://{}", srv.local_addr().unwrap());
        let me = site.clone();
        let t = std::thread::spawn(move || {
            let answers = [("401 Unauthorized", "{\"error\":\"unauthorized_client\"}".to_string()), ("200 OK", "{\"client_id\":\"baru\"}".into()),
                ("200 OK", format!("{{\"device_code\":\"rahasia\",\"user_code\":\"AB-12\",\"verification_uri\":\"{me}/oauth/device\",\"interval\":1}}")),
                ("400 Bad Request", "{\"error\":\"authorization_pending\"}".into()), ("200 OK", "{\"access_token\":\"hf_d\",\"refresh_token\":\"r\"}".into()),
                ("200 OK", "{\"device_code\":\"x\",\"user_code\":\"y\",\"verification_uri\":\"https://jahat.example/\"}".into())];
            answers.iter().map(|(code, out)| {
                let (mut s, _) = srv.accept().unwrap();
                let (mut raw, mut b) = (String::new(), [0u8; 8192]);
                loop {
                    let n = s.read(&mut b).unwrap(); raw += &String::from_utf8_lossy(&b[..n]);
                    let Some((h, body)) = raw.split_once("\r\n\r\n") else { continue };
                    let len: usize = h.lines().find_map(|l| l.to_lowercase().strip_prefix("content-length:").map(|x| x.trim().parse().unwrap())).unwrap_or(0);
                    if body.len() >= len { break; }
                }
                write!(s, "HTTP/1.1 {code}\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{out}", out.len()).unwrap();
                raw
            }).collect::<Vec<_>>()
        });
        let d = Device::start_at(&site, &json!({"client_id": "lama"})).unwrap();
        assert_eq!((d.user_code.as_str(), d.client.as_str()), ("AB-12", "baru"));
        let v = d.wait().unwrap()["session"].clone();
        assert_eq!((v["access_token"].as_str(), v["client_id"].as_str(), v["kind"].as_str()), (Some("hf_d"), Some("baru"), Some("hf")));
        assert!(Device::start_at(&site, &json!({"client_id": "baru"})).is_err()); // alamat asing ditolak
        let raw = t.join().unwrap();
        assert!(raw[1].contains("device_code") && raw[3].contains("device_code=rahasia"));
        let c = Device { client: "c".into(), code: "c".into(), every: 5, end: Instant::now(), site, id: 0, user_code: String::new(), url: String::new() };
        assert_eq!(c.wait().unwrap()["cancelled"], true);
    }
    #[test] fn register_and_sign_in() {
        let _one = oauth::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let srv = TcpListener::bind("127.0.0.1:0").unwrap();
        let site = format!("http://{}", srv.local_addr().unwrap());
        let t = std::thread::spawn(move || (0..2).map(|i| {
            let (mut s, _) = srv.accept().unwrap();
            let (mut raw, mut b) = (String::new(), [0u8; 8192]);
            loop {
                let n = s.read(&mut b).unwrap(); raw += &String::from_utf8_lossy(&b[..n]);
                let Some((h, body)) = raw.split_once("\r\n\r\n") else { continue };
                let len: usize = h.lines().find_map(|l| l.to_lowercase().strip_prefix("content-length:").map(|x| x.trim().parse().unwrap())).unwrap_or(0);
                if body.len() >= len { break; }
            }
            let out = if i == 0 { "{\"client_id\":\"c1\"}" } else { "{\"access_token\":\"hf_a\",\"refresh_token\":\"r\",\"expires_in\":28800}" };
            write!(s, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{out}", out.len()).unwrap();
            raw
        }).collect::<Vec<_>>());
        let l = Login::start_at(&site, &json!({})).unwrap();
        let q: HashMap<_, _> = Url::parse(&l.url).unwrap().query_pairs().into_owned().collect();
        assert_eq!((q["client_id"].as_str(), q["scope"].contains("inference-api")), ("c1", true));
        let port = Url::parse(&q["redirect_uri"]).unwrap().port().unwrap();
        let w = std::thread::spawn(move || l.wait());
        let mut s = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
        write!(s, "GET /callback?code=k&state={} HTTP/1.1\r\n\r\n", q["state"]).unwrap();
        s.read_to_string(&mut String::new()).unwrap();
        let v = w.join().unwrap().unwrap()["session"].clone();
        assert_eq!((v["access_token"].as_str(), v["kind"].as_str()), (Some("hf_a"), Some("hf")));
        let raw = t.join().unwrap();
        assert!(raw[0].starts_with("POST /oauth/register ") && raw[1].starts_with("POST /oauth/token "));
        let form: HashMap<String, String> = url::form_urlencoded::parse(raw[1].split("\r\n\r\n").nth(1).unwrap().as_bytes()).into_owned().collect();
        assert_eq!(B64.encode(digest::digest(&digest::SHA256, form["code_verifier"].as_bytes())), q["code_challenge"]);
        // Sesi tanpa refresh token yang sudah habis harus diminta login ulang.
        assert_eq!(crate::chatgpt::refresh(&json!({"kind":"hf","client_id":"c1","access_token":"x","expires_at":1})).unwrap()["dead"], true);
    }
}
