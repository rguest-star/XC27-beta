//! Bagian bersama untuk login OAuth: angka acak dan penangkap callback di localhost HP ini.
use base64::{engine::general_purpose::URL_SAFE_NO_PAD as B64, Engine};
use ring::rand::{SecureRandom, SystemRandom};
use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, Instant};
use url::Url;

pub(crate) static CURRENT: AtomicU64 = AtomicU64::new(0);

/// Tes login berjalan bergantian karena CURRENT bersifat global.
#[cfg(test)]
pub(crate) static TEST_LOCK: std::sync::Mutex<()> = std::sync::Mutex::new(());

pub(crate) fn random() -> Result<String, String> {
    let mut b = [0u8; 32];
    SystemRandom::new().fill(&mut b).map_err(|_| "Gagal membuat angka acak.")?;
    Ok(B64.encode(b))
}

pub(crate) fn request_target(s: &mut TcpStream) -> Option<String> {
    s.set_nonblocking(false).ok()?;
    s.set_read_timeout(Some(Duration::from_secs(3))).ok()?;
    let (mut buf, mut part) = (Vec::new(), [0u8; 1024]);
    while !buf.windows(4).any(|w| w == b"\r\n\r\n") && buf.len() < 16384 {
        match s.read(&mut part) { Ok(n) if n > 0 => buf.extend_from_slice(&part[..n]), _ => break }
    }
    let text = String::from_utf8_lossy(&buf);
    let mut w = text.lines().next()?.split(' ');
    if w.next()? != "GET" { return None; }
    w.next().map(String::from)
}

/// Browser sedang di depan, jadi Android bisa menahan jaringan aplikasi ini sebentar. Ulangi sampai pengguna kembali.
pub(crate) fn patient<T>(id: u64, f: impl Fn() -> Result<T, String>) -> Result<T, String> {
    let end = Instant::now() + Duration::from_secs(120);
    loop {
        match f() {
            Err(e) if e.starts_with("Tidak bisa") && Instant::now() < end && CURRENT.load(Ordering::SeqCst) == id => std::thread::sleep(Duration::from_millis(1500)),
            r => return r,
        }
    }
}

/// Login baru membatalkan yang lama, lalu menunggu port-nya dilepas. Pendaftaran pertama memakai port tetap.
pub(crate) fn take_port(port: u16) -> std::io::Result<(TcpListener, u64)> {
    let id = CURRENT.fetch_add(1, Ordering::SeqCst) + 1;
    for _ in 0..15 {
        if let Ok(l) = TcpListener::bind(("127.0.0.1", port)) { return Ok((l, id)); }
        std::thread::sleep(Duration::from_millis(100));
    }
    Ok((TcpListener::bind("127.0.0.1:0")?, id))
}

/// Tanda + di dalam kode harus tetap +, bukan berubah menjadi spasi.
pub(crate) fn plus(target: &str) -> String {
    let Some((path, q)) = target.split_once('?') else { return target.into() };
    let q: Vec<String> = q.split('&').map(|p| if p.starts_with("code=") { p.replace('+', "%2B") } else { p.into() }).collect();
    format!("{path}?{}", q.join("&"))
}

/// Alamat callback yang ditempel pengguna karena browsernya tidak bisa membukanya. Hanya dikirim ke HP ini sendiri.
pub fn paste(address: &str) -> Result<(), String> {
    let bad = || "Alamatnya tidak cocok. Salin seluruh alamat yang diawali http://127.0.0.1".to_string();
    let u = Url::parse(address.trim()).map_err(|_| bad())?;
    if u.scheme() != "http" || !matches!(u.host_str(), Some("127.0.0.1" | "localhost")) || !u.query_pairs().any(|(k, _)| k == "state") { return Err(bad()); }
    let port = u.port().ok_or_else(bad)?;
    let mut s = TcpStream::connect_timeout(&([127, 0, 0, 1], port).into(), Duration::from_secs(3)).map_err(|_| "Login ini sudah berakhir. Mulai login lagi.")?;
    write!(s, "GET {}?{} HTTP/1.1\r\nHost: 127.0.0.1\r\n\r\n", u.path(), u.query().unwrap_or("")).map_err(|_| "Login ini sudah berakhir. Mulai login lagi.")?;
    let mut out = String::new();
    let _ = s.set_read_timeout(Some(Duration::from_secs(5)));
    let _ = s.read_to_string(&mut out);
    if out.starts_with("HTTP/1.1 404") { return Err("Alamat ini dari percobaan login yang lama. Mulai login lagi.".into()); }
    Ok(())
}

pub(crate) const DONE: &str = "Izin diterima.<br>Kembali ke XC27 untuk menyelesaikan login.";
pub(crate) const REFUSED: &str = "Login belum berhasil.<br>Lihat alasannya di XC27.";

pub(crate) fn page(s: &mut TcpStream, status: &str, msg: &str) {
    let body = format!("<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width'><title>XC27</title><body style='font:20px sans-serif;text-align:center;padding:20vh 24px'>{msg}<p><a style='display:inline-block;margin-top:24px;padding:14px 28px;border-radius:28px;background:#c8323c;color:#fff;text-decoration:none' href='intent://login#Intent;scheme=xc27;package=id.terjun.agent;end'>Kembali ke XC27</a>");
    let _ = write!(s, "HTTP/1.1 {status}\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\n\r\n{body}", body.len());
}
