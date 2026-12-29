//! "Sign in with ChatGPT" resmi untuk aplikasi lokal: aplikasi mendaftar sebagai dirinya sendiri (XC27),
//! pengguna menyetujui, lalu permintaan memakai paket ChatGPT miliknya.
//! Acuan: https://developers.openai.com/siwc/token-sharing-open-source
use crate::oauth::{self, page, random, request_target};
use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64, Engine};
use ring::{digest, signature};
use serde_json::{json, Value};
use std::net::TcpListener;
use std::sync::atomic::Ordering;
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};
use url::Url;

pub const API: &str = "https://api.openai.com/v1";
const AUTH: &str = "https://auth.openai.com";
const PLAN: &str = "chatgpt.tokens.use.direct";

pub struct Login {
    listener: TcpListener, verifier: String, state: String, nonce: String, redirect: String,
    client: Option<String>, sub: Option<String>, host: String, auth: String, id: u64, pub url: String,
}

fn now() -> u64 { SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_secs()).unwrap_or(0) }

pub(crate) fn text(v: &Value, k: &str) -> Option<String> { v[k].as_str().filter(|s| !s.is_empty()).map(String::from) }

impl Login {
    /// `saved`: {"client_id","sub"} dari login sebelumnya, atau {} untuk pendaftaran pertama.
    pub fn start(saved: &Value, host: &str) -> Result<Self, String> { Self::start_at(AUTH, saved, host) }

    fn start_at(auth: &str, saved: &Value, host: &str) -> Result<Self, String> {
        let io = |e: std::io::Error| format!("Tidak bisa membuka penangkap login: {e}");
        let (listener, id) = oauth::take_port(1455).map_err(io)?;
        listener.set_nonblocking(true).map_err(io)?;
        let redirect = format!("http://127.0.0.1:{}/auth/callback", listener.local_addr().map_err(io)?.port());
        let (verifier, state, nonce) = (random()?, random()?, random()?);
        let challenge = B64.encode(digest::digest(&digest::SHA256, verifier.as_bytes()));
        let client = text(saved, "client_id");
        let mut u = Url::parse(&format!("{auth}/api/accounts/authorize")).map_err(|e| e.to_string())?;
        {
            let mut q = u.query_pairs_mut();
            q.append_pair("client_id", client.as_deref().unwrap_or("dynamic_agent_client"));
            if client.is_none() { q.append_pair("agent_name_hint", "XC27"); }
            q.append_pair("ext_agent_host_id", host).append_pair("response_type", "code").append_pair("redirect_uri", &redirect)
                .append_pair("scope", &format!("openid profile email offline_access resource.invoke {PLAN}"))
                .append_pair("resource", API).append_pair("state", &state).append_pair("nonce", &nonce)
                .append_pair("code_challenge_method", "S256").append_pair("code_challenge", &challenge);
        }
        Ok(Login { listener, verifier, state, nonce, redirect, client, sub: text(saved, "sub"), host: host.into(),
            auth: auth.into(), id,
            url: u.to_string().replace('+', "%20") }) // spasi sebagai %20, sesuai panduan
    }

    pub fn wait(self) -> Result<Value, String> {
        let end = Instant::now() + Duration::from_secs(600);
        loop {
            if oauth::CURRENT.load(Ordering::SeqCst) != self.id { return Ok(json!({"cancelled": true})); }
            if Instant::now() > end { return Err("Login kedaluwarsa. Coba lagi.".into()); }
            let Ok((mut s, _)) = self.listener.accept() else { std::thread::sleep(Duration::from_millis(100)); continue };
            let q = request_target(&mut s).and_then(|t| Url::parse("http://127.0.0.1").ok()?.join(&oauth::plus(&t)).ok());
            let get = |k: &str| q.as_ref().and_then(|u| u.query_pairs().find(|(n, _)| n == k).map(|(_, v)| v.into_owned()));
            if q.as_ref().map(|u| u.path()) != Some("/auth/callback") || get("state").as_deref() != Some(&self.state) {
                page(&mut s, "404 Not Found", "Tidak ditemukan.");
                continue;
            }
            let about = get("error_description").map(|d| format!(" ({})", crate::agent::cut(&d, 200))).unwrap_or_default();
            // Halaman dijawab dulu, supaya browser tidak menggantung selama token ditukar.
            page(&mut s, "200 OK", if get("code").is_some() { oauth::DONE } else { oauth::REFUSED });
            drop(s);
            return match (get("error"), get("code")) {
                (None, Some(code)) => {
                    let issued = get("client_id").filter(|c| c != "dynamic_agent_client").or(self.client.clone());
                    let began = Instant::now();
                    match self.finish(&code, get("client_id"), get("scope")) {
                        // Kodenya kedaluwarsa atau sudah terpakai: ulangi izin dengan identitas yang sudah diberikan, jangan mendaftar lagi.
                        Err(e) if e.contains("invalid_grant") => Ok(json!({"error": format!("{e} (kode ditukar dalam {} detik)", began.elapsed().as_secs()), "again": true, "client_id": issued})),
                        r => r,
                    }
                }
                (Some(e), _) if e != "access_denied" => Err(format!("ChatGPT menolak login: {}{about}", crate::agent::cut(&e, 100))),
                _ => Err(format!("Izin tidak diberikan di halaman ChatGPT (access_denied){about}. Bisa karena kamu menekan Batal, atau akun ini belum boleh memakai paketnya di aplikasi lain.")),
            };
        }
    }

    fn finish(&self, code: &str, issued: Option<String>, granted: Option<String>) -> Result<Value, String> {
        let client = match (&self.client, issued) {
            (Some(a), Some(b)) if *a != b => return Err("Identitas aplikasi tidak cocok. Pilih \"Pakai akun lain\", lalu login lagi.".into()),
            (Some(a), _) => a.clone(),
            (None, Some(b)) if b != "dynamic_agent_client" => b,
            _ => return Err("Pendaftaran di ChatGPT belum selesai. Coba login lagi.".into()),
        };
        let v = oauth::patient(self.id, || post("ChatGPT", &format!("{}/api/accounts/oauth/token", self.auth), &[("grant_type", "authorization_code"), ("client_id", &client),
            ("code", code), ("code_verifier", &self.verifier), ("redirect_uri", &self.redirect), ("resource", API)]))?;
        let id = text(&v, "id_token").ok_or("ChatGPT tidak mengirim bukti identitas.")?;
        let claims = oauth::patient(self.id, || verify(&self.auth, &id, &client, Some(&self.nonce)))?;
        let sub = text(&claims, "sub").ok_or("Identitas ChatGPT tidak terbaca.")?;
        if self.sub.as_ref().map_or(false, |s| *s != sub) {
            return Err("Ini akun ChatGPT yang berbeda. Pilih \"Pakai akun lain\" dulu.".into());
        }
        let mut s = json!({"client_id": client, "sub": sub, "email": claims["email"], "host": self.host});
        keep(&mut s, &v)?;
        if s["scope"].is_null() { if let Some(g) = granted { s["scope"] = json!(g); } }
        // Menurut OAuth, izin yang tidak disebut berarti sama persis dengan yang diminta.
        if !s["scope"].is_null() && !s["scope"].as_str().unwrap_or("").split(' ').any(|x| x == PLAN) {
            return Err("Login-nya berhasil, tapi ChatGPT tidak memberi izin memakai paket. Akun Free memang tidak bisa; perlu Go, Plus, Pro, atau Business. Kalau paketmu sudah itu, login lagi dan setujui pemakaian paketnya.".into());
        }
        Ok(json!({ "session": s }))
    }
}

pub(crate) fn keep(s: &mut Value, v: &Value) -> Result<(), String> {
    s["access_token"] = json!(text(v, "access_token").ok_or("Layanan login tidak mengirim token.")?);
    for k in ["refresh_token", "id_token", "scope"] { if let Some(x) = text(v, k) { s[k] = json!(x); } }
    s["expires_at"] = json!(now() + v["expires_in"].as_u64().unwrap_or(3600));
    s["earliest_refresh_at"] = v["earliest_refresh_at"].clone();
    Ok(())
}

/// Kode error OAuth atau API, bila ada.
pub fn code_of(body: &str) -> String {
    let v: Value = serde_json::from_str(body).unwrap_or_default();
    v["error"]["code"].as_str().or(v["error"].as_str()).unwrap_or("").to_string()
}

pub(crate) fn post(name: &str, url: &str, form: &[(&str, &str)]) -> Result<Value, String> {
    match crate::agent::client().post(url).send_form(form) {
        Ok(r) => r.into_json().map_err(|_| format!("Balasan {name} tidak terbaca.")),
        Err(ureq::Error::Status(c, r)) => {
            let body = r.into_string().unwrap_or_default();
            let v: Value = serde_json::from_str(&body).unwrap_or_default();
            let why = v["error_description"].as_str().or(v["error"]["message"].as_str()).unwrap_or("");
            let why = if why.is_empty() { String::new() } else { format!(" Penjelasannya: {}", crate::agent::cut(why, 200)) };
            Err(format!("{name} menolak permintaan login ({c} {}).{why}", crate::agent::cut(&code_of(&body), 60)))
        }
        Err(ureq::Error::Transport(t)) => Err(format!("Tidak bisa menghubungi {name}: {t}")),
    }
}

fn get(url: &str) -> Result<Value, String> {
    crate::agent::client().get(url).call().map_err(|e| format!("Tidak bisa memeriksa identitas ChatGPT: {e}"))?
        .into_json().map_err(|_| "Data pemeriksaan ChatGPT tidak terbaca.".into())
}

/// Periksa tanda tangan, penerbit, tujuan, masa berlaku, dan nonce dari ID token.
fn verify(auth: &str, token: &str, client: &str, nonce: Option<&str>) -> Result<Value, String> {
    let bad = || "Bukti identitas ChatGPT tidak sah.".to_string();
    let part: Vec<&str> = token.split('.').collect();
    if part.len() != 3 { return Err(bad()); }
    let dec = |s: &str| B64.decode(s.trim_end_matches('=')).map_err(|_| bad());
    let head: Value = serde_json::from_slice(&dec(part[0])?).map_err(|_| bad())?;
    let claims: Value = serde_json::from_slice(&dec(part[1])?).map_err(|_| bad())?;
    let conf = get(&format!("{auth}/.well-known/openid-configuration"))?;
    let jwks = conf["jwks_uri"].as_str().filter(|u| u.starts_with(auth)).ok_or_else(bad)?;
    let keys = get(jwks)?;
    let key = keys["keys"].as_array().and_then(|a| a.iter().find(|k| k["kid"] == head["kid"])).ok_or_else(bad)?;
    let part_of = |k: &str| dec(key[k].as_str().unwrap_or(""));
    let (msg, sig) = (format!("{}.{}", part[0], part[1]), dec(part[2])?);
    match head["alg"].as_str() {
        Some("RS256") => signature::RsaPublicKeyComponents { n: part_of("n")?, e: part_of("e")? }
            .verify(&signature::RSA_PKCS1_2048_8192_SHA256, msg.as_bytes(), &sig).map_err(|_| bad())?,
        Some("ES256") => {
            let point = [vec![4u8], part_of("x")?, part_of("y")?].concat();
            signature::UnparsedPublicKey::new(&signature::ECDSA_P256_SHA256_FIXED, point).verify(msg.as_bytes(), &sig).map_err(|_| bad())?
        }
        _ => return Err(bad()),
    }
    let aud = claims["aud"] == client || claims["aud"].as_array().map_or(false, |a| a.iter().any(|x| x == client));
    let fresh = claims["exp"].as_u64().map_or(false, |e| e + 60 > now());
    if !aud || !fresh || claims["iss"] != conf["issuer"] || nonce.map_or(false, |n| claims["nonce"] != n) { return Err(bad()); }
    Ok(claims)
}

/// Perbarui token bila hampir habis. {"session":..} harus langsung disimpan karena refresh token selalu berganti.
/// {"dead":true} berarti pengguna harus login lagi.
pub fn refresh(s: &Value) -> Result<Value, String> { refresh_at(AUTH, s) }

fn refresh_at(auth: &str, s: &Value) -> Result<Value, String> {
    let exp = s["expires_at"].as_u64().unwrap_or(0);
    if exp > now() + 300 { return Ok(json!({ "session": s })); }
    let early = s["earliest_refresh_at"].as_u64().or_else(|| s["earliest_refresh_at"].as_f64().map(|f| f as u64)).unwrap_or(0);
    if early > now() && exp > now() + 20 { return Ok(json!({ "session": s })); }
    let (Some(c), Some(r)) = (text(s, "client_id"), text(s, "refresh_token")) else { return Ok(json!({"dead": true})) };
    let r = if s["kind"] == "hf" {
        post("Hugging Face", &format!("{}/oauth/token", crate::hf::SITE), &[("grant_type", "refresh_token"), ("client_id", &c), ("refresh_token", &r)])
    } else {
        post("ChatGPT", &format!("{auth}/api/accounts/oauth/token"), &[("grant_type", "refresh_token"), ("client_id", &c), ("refresh_token", &r), ("resource", API)])
    };
    match r {
        Ok(v) => { let mut n = s.clone(); keep(&mut n, &v)?; Ok(json!({ "session": n })) }
        Err(e) if ["invalid_grant", "invalid_refresh_token", "token_expired", "refresh_token_"].iter().any(|k| e.contains(k)) => Ok(json!({"dead": true})),
        Err(e) => Err(e),
    }
}

/// true bila ChatGPT mengonfirmasi izinnya sudah dicabut.
pub fn revoke(s: &Value) -> bool {
    if s["kind"] == "hf" { return crate::hf::revoke(s); }
    let (Some(c), Some(r)) = (text(s, "client_id"), text(s, "refresh_token")) else { return false };
    let Ok(conf) = get(&format!("{AUTH}/.well-known/openid-configuration")) else { return false };
    let Some(url) = conf["revocation_endpoint"].as_str().filter(|u| u.starts_with(AUTH)) else { return false };
    crate::agent::client().post(url).send_form(&[("token", &r), ("token_type_hint", "refresh_token"), ("client_id", &c)]).is_ok()
}

/// Ubah pesan gaya chat menjadi permintaan Responses API.
pub fn body(model: &str, messages: &Value, effort: &str) -> Value {
    let mut input = vec![];
    let mut instructions = String::new();
    for m in messages.as_array().into_iter().flatten() {
        let role = m["role"].as_str().unwrap_or("user");
        if role == "system" { instructions += m["content"].as_str().unwrap_or(""); continue; }
        let kind = if role == "assistant" { "output_text" } else { "input_text" };
        let content: Vec<Value> = match &m["content"] {
            Value::String(t) => vec![json!({"type": kind, "text": t})],
            Value::Array(a) => a.iter().map(|p| if p["type"] == "image_url" {
                json!({"type": "input_image", "image_url": p["image_url"]["url"]})
            } else { json!({"type": kind, "text": p["text"]}) }).collect(),
            _ => vec![],
        };
        input.push(json!({"role": role, "content": content}));
    }
    let mut b = json!({"model": model, "instructions": instructions, "input": input, "store": false, "stream": true});
    if !effort.is_empty() { b["reasoning"] = json!({"effort": effort}); }
    b
}

/// Gabungkan aliran jawaban; hanya sah setelah response.completed. Mengembalikan teks dan jumlah token.
pub fn read(stream: &str) -> Result<(String, u64), String> {
    let (mut out, mut tokens, mut done) = (String::new(), 0, false);
    for l in stream.lines() {
        let Some(d) = l.trim().strip_prefix("data:") else { continue };
        let Ok(v) = serde_json::from_str::<Value>(d.trim()) else { continue };
        match v["type"].as_str().unwrap_or("") {
            "response.output_text.delta" => out += v["delta"].as_str().unwrap_or(""),
            "response.completed" => { done = true; tokens = v["response"]["usage"]["total_tokens"].as_u64().unwrap_or(0); }
            "response.failed" | "response.incomplete" | "error" => {
                let e = [&v["response"]["error"], &v["error"], &v["response"]["incomplete_details"], &v["message"]].into_iter().find(|x| !x.is_null());
                return Err(format!("Error dari ChatGPT: {}", crate::agent::cut(&e.map(|x| x.to_string()).unwrap_or_default(), 300)));
            }
            _ => {}
        }
    }
    if !done { return Err("Jawaban ChatGPT terputus di tengah.".into()); }
    if out.trim().is_empty() { return Err("Model membalas kosong.".into()); }
    Ok((out, tokens))
}

#[cfg(test)]
mod tests {
    use super::*;
    use ring::signature::KeyPair;
    use std::collections::HashMap;
    use std::io::{Read, Write};
    use std::net::TcpStream;

    /// OpenAI tiruan: menandatangani ID token sungguhan (ES256) dan memeriksa PKCE.
    const BAD: &str = r#"{"error":"invalid_grant","error_description":"code expire"}"#;
    #[test] fn sign_in_and_refresh() {
        let _one = oauth::TEST_LOCK.lock().unwrap_or_else(|e| e.into_inner());
        let rng = ring::rand::SystemRandom::new();
        let alg = &signature::ECDSA_P256_SHA256_FIXED_SIGNING;
        let doc = signature::EcdsaKeyPair::generate_pkcs8(alg, &rng).unwrap();
        let pair = signature::EcdsaKeyPair::from_pkcs8(alg, doc.as_ref(), &rng).unwrap();
        let pt = pair.public_key().as_ref().to_vec();
        let srv = TcpListener::bind("127.0.0.1:0").unwrap();
        let auth = format!("http://{}", srv.local_addr().unwrap());
        let host = "urn:uuid:1";
        let l = Login::start_at(&auth, &json!({}), host).unwrap();
        let q: HashMap<_, _> = Url::parse(&l.url).unwrap().query_pairs().into_owned().collect();
        assert_eq!((q["client_id"].as_str(), q["agent_name_hint"].as_str(), q["ext_agent_host_id"].as_str()), ("dynamic_agent_client", "XC27", host));
        assert!(l.url.contains("openid%20profile") && !l.url.contains('+'));
        assert!(q["redirect_uri"].starts_with("http://127.0.0.1:") && q["scope"].contains(PLAN));
        let fresh = std::sync::Arc::new(std::sync::Mutex::new((q["nonce"].clone(), q["code_challenge"].clone())));
        let (a2, now_) = (auth.clone(), fresh.clone());
        drop(l);
        std::thread::spawn(move || for c in srv.incoming() {
            let mut s = c.unwrap();
            let (mut raw, mut b) = (String::new(), [0u8; 8192]);
            loop {
                let n = s.read(&mut b).unwrap(); if n == 0 { break; }
                raw += &String::from_utf8_lossy(&b[..n]);
                let Some((h, body)) = raw.split_once("\r\n\r\n") else { continue };
                let len = h.lines().find_map(|l| l.to_lowercase().strip_prefix("content-length:").map(|x| x.trim().parse::<usize>().unwrap())).unwrap_or(0);
                if body.len() >= len { break; }
            }
            let form: HashMap<String, String> = url::form_urlencoded::parse(raw.split("\r\n\r\n").nth(1).unwrap().as_bytes()).into_owned().collect();
            let out = if raw.starts_with("GET /.well-known") { json!({"issuer": a2, "jwks_uri": format!("{a2}/jwks")}) }
            else if raw.starts_with("GET /jwks") { json!({"keys":[{"kid":"k1","x":B64.encode(&pt[1..33]),"y":B64.encode(&pt[33..])}]}) }
            else if form["grant_type"] == "refresh_token" {
                assert_eq!((form["client_id"].as_str(), form["refresh_token"].as_str()), ("app_xc27", "r1"));
                json!({"access_token":"a2","refresh_token":"r2","expires_in":3600})
            } else if form["code"] == "basi" {
                write!(s, "HTTP/1.1 400 Bad Request\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{BAD}", BAD.len()).unwrap();
                continue;
            } else {
                let (nonce, challenge) = now_.lock().unwrap().clone();
                assert_eq!((form["client_id"].as_str(), form["code"].as_str(), form["resource"].as_str()), ("app_xc27", "kode", API));
                assert_eq!(B64.encode(digest::digest(&digest::SHA256, form["code_verifier"].as_bytes())), challenge);
                let m = format!("{}.{}", B64.encode(r#"{"alg":"ES256","kid":"k1"}"#),
                    B64.encode(json!({"iss":a2,"aud":"app_xc27","sub":"u1","email":"a@b.c","nonce":nonce,"exp":now()+600}).to_string()));
                let sig = B64.encode(pair.sign(&ring::rand::SystemRandom::new(), m.as_bytes()).unwrap());
                json!({"access_token":"a1","refresh_token":"r1","id_token":format!("{m}.{sig}"),"expires_in":3600,"scope":format!("openid {PLAN}")})
            }.to_string();
            write!(s, "HTTP/1.1 200 OK\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{out}", out.len()).unwrap();
        });
        // Kode basi: identitas aplikasi disimpan untuk mencoba lagi.
        {
            let l = Login::start_at(&auth, &json!({}), host).unwrap();
            let q: HashMap<_, _> = Url::parse(&l.url).unwrap().query_pairs().into_owned().collect();
            let w = std::thread::spawn(move || l.wait());
            oauth::paste(&format!("{}?code=basi&client_id=app_xc27&state={}", q["redirect_uri"], q["state"])).unwrap();
            let r = w.join().unwrap().unwrap();
            assert_eq!((&r["again"], &r["client_id"]), (&json!(true), &json!("app_xc27")));
            assert!(r["error"].as_str().unwrap().contains("code expire"));
        }
        let l = Login::start_at(&auth, &json!({}), host).unwrap();
        let q: HashMap<_, _> = Url::parse(&l.url).unwrap().query_pairs().into_owned().collect();
        *fresh.lock().unwrap() = (q["nonce"].clone(), q["code_challenge"].clone());
        let port = Url::parse(&q["redirect_uri"]).unwrap().port().unwrap();
        let hit = |t: String| { let mut s = TcpStream::connect(("127.0.0.1", port)).unwrap(); write!(s, "GET {t} HTTP/1.1\r\n\r\n").unwrap(); let mut o = String::new(); s.read_to_string(&mut o).unwrap(); o };
        let w = std::thread::spawn(move || l.wait());
        assert!(hit("/auth/callback?code=kode&client_id=x&state=palsu".into()).contains("404"));
        // Alamat yang ditempel pengguna: yang asing atau lama ditolak, yang benar menyelesaikan login.
        assert!(oauth::paste("https://jahat.example/auth/callback?code=a&state=b").is_err());
        assert!(oauth::paste(&format!("http://127.0.0.1:{port}/auth/callback?code=a&state=lama")).is_err());
        oauth::paste(&format!(" http://127.0.0.1:{port}/auth/callback?code=kode&client_id=app_xc27&state={} ", q["state"])).unwrap();
        let mut s = w.join().unwrap().unwrap()["session"].clone();
        assert_eq!((s["client_id"].as_str(), s["sub"].as_str(), s["access_token"].as_str()), (Some("app_xc27"), Some("u1"), Some("a1")));
        // Belum waktunya: token lama dipakai. Hampir habis: diganti, termasuk refresh token-nya.
        assert_eq!(refresh_at(&auth, &s).unwrap()["session"]["access_token"], "a1");
        let good = s["id_token"].as_str().unwrap().to_string();
        assert!(verify(&auth, &good, "aplikasi_lain", None).is_err());
        assert!(verify(&auth, &good.replacen('.', ".A", 1), "app_xc27", None).is_err());
        s["expires_at"] = json!(now() + 10);
        let n = refresh_at(&auth, &s).unwrap()["session"].clone();
        assert_eq!((n["access_token"].as_str(), n["refresh_token"].as_str(), n["sub"].as_str()), (Some("a2"), Some("r2"), Some("u1")));
    }

    #[test] fn responses_format() {
        let b = body("gpt-x", &json!([{"role":"system","content":"aturan"},{"role":"user","content":[{"type":"text","text":"hai"},{"type":"image_url","image_url":{"url":"data:x"}}]},{"role":"assistant","content":"ok"}]), "low");
        assert_eq!((&b["store"], &b["stream"], &b["instructions"]), (&json!(false), &json!(true), &json!("aturan")));
        assert_eq!(b["input"][0]["content"][1], json!({"type":"input_image","image_url":"data:x"}));
        assert_eq!(b["input"][1]["content"][0]["type"], "output_text");
        let ok = "event: x\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"ha\"}\n\ndata: {\"type\":\"response.output_text.delta\",\"delta\":\"lo\"}\n\n";
        assert!(read(ok).is_err());
        assert_eq!(read(&format!("{ok}data: {{\"type\":\"response.completed\",\"response\":{{\"usage\":{{\"total_tokens\":7}}}}}}\n")).unwrap(), ("halo".into(), 7));
        assert!(read("data: {\"type\":\"response.failed\",\"response\":{\"error\":{\"code\":\"x\"}}}").is_err());
    }
}
