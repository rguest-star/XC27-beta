//! Jembatan JNI antara Java (id.terjun.agent.Native) dan agent.rs.
#![recursion_limit = "512"]
pub mod agent;
pub mod chatgpt;
pub mod hf;
pub mod live;
pub mod oauth;
use agent::Agent;
use jni::objects::{JClass, JString};
use jni::sys::{jlong, jstring};
use jni::JNIEnv;
use serde_json::{json, Value};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Mutex;

fn s(env: &mut JNIEnv, j: &JString) -> String {
    env.get_string(j).map(|x| x.into()).unwrap_or_default()
}

fn reply(env: &mut JNIEnv, f: impl FnOnce() -> Result<Value, String>) -> jstring {
    let v = match catch_unwind(AssertUnwindSafe(f)) {
        Ok(Ok(v)) => v,
        Ok(Err(e)) => json!({ "error": e }),
        Err(_) => json!({"error": "Kesalahan internal di bagian Rust."}),
    };
    env.new_string(v.to_string()).map(|x| x.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_create<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>,
    base: JString<'l>, key: JString<'l>, model: JString<'l>, backup: JString<'l>, about: JString<'l>, task: JString<'l>) -> jlong {
    let a = Agent::new(&s(&mut env, &base), &s(&mut env, &key), &s(&mut env, &model), &s(&mut env, &backup), &s(&mut env, &about), &s(&mut env, &task));
    Box::into_raw(Box::new(Mutex::new(a))) as jlong
}

/// Membatalkan jeda coba-ulang. Aman dipanggil dari thread mana pun.
#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_cancel<'l>(_e: JNIEnv<'l>, _c: JClass<'l>, on: jni::sys::jboolean) {
    agent::CANCEL.store(on != 0, std::sync::atomic::Ordering::SeqCst);
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_visual<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, app: JString<'l>) -> jni::sys::jboolean {
    agent::visual(&s(&mut env, &app)) as jni::sys::jboolean
}

/// `h` harus berasal dari create() dan belum di-free().
#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_step<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>,
    h: jlong, obs: JString<'l>, jpeg: JString<'l>) -> jstring {
    let (o, j) = (s(&mut env, &obs), s(&mut env, &jpeg));
    reply(&mut env, || {
        if h == 0 { return Err("Sesi sudah ditutup.".into()); }
        let m = unsafe { &*(h as *const Mutex<Agent>) };
        let obs: Value = serde_json::from_str(&o).map_err(|e| format!("Data layar rusak: {e}"))?;
        m.lock().map_err(|_| "Sesi rusak.".to_string())?.step(&obs, &j)
    })
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_free<'l>(_e: JNIEnv<'l>, _c: JClass<'l>, h: jlong) {
    if h != 0 { drop(unsafe { Box::from_raw(h as *mut Mutex<Agent>) }); }
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_models<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>,
    base: JString<'l>, key: JString<'l>) -> jstring {
    let (b, k) = (s(&mut env, &base), s(&mut env, &key));
    reply(&mut env, || agent::list_models(&b, &k).map(|m| json!({ "models": m })))
}

static CHATGPT: Mutex<Option<chatgpt::Login>> = Mutex::new(None);

fn parse(s: &str) -> Value { serde_json::from_str(s).unwrap_or_else(|_| json!({})) }

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_chatgptStart<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, saved: JString<'l>, host: JString<'l>) -> jstring {
    let (v, h) = (parse(&s(&mut env, &saved)), s(&mut env, &host));
    reply(&mut env, || {
        let l = chatgpt::Login::start(&v, &h)?;
        let url = l.url.clone();
        *CHATGPT.lock().map_err(|_| "Sesi login rusak.")? = Some(l);
        Ok(json!({ "url": url }))
    })
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_chatgptWait<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>) -> jstring {
    reply(&mut env, || {
        let l = CHATGPT.lock().map_err(|_| "Sesi login rusak.")?.take();
        l.ok_or("Login belum dimulai.")?.wait()
    })
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_chatgptRefresh<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, session: JString<'l>) -> jstring {
    let v = parse(&s(&mut env, &session));
    reply(&mut env, || chatgpt::refresh(&v))
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_chatgptRevoke<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, session: JString<'l>) -> jni::sys::jboolean {
    let v = parse(&s(&mut env, &session));
    catch_unwind(|| chatgpt::revoke(&v)).unwrap_or(false) as jni::sys::jboolean
}

static HF: Mutex<Option<hf::Login>> = Mutex::new(None);

/// Bisa menghubungi jaringan untuk mendaftar; panggil dari thread latar.
#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_hfStart<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, saved: JString<'l>) -> jstring {
    let v = parse(&s(&mut env, &saved));
    reply(&mut env, || {
        let l = hf::Login::start(&v)?;
        let url = l.url.clone();
        *HF.lock().map_err(|_| "Sesi login rusak.")? = Some(l);
        Ok(json!({ "url": url }))
    })
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_hfWait<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>) -> jstring {
    reply(&mut env, || {
        let l = HF.lock().map_err(|_| "Sesi login rusak.")?.take();
        l.ok_or("Login belum dimulai.")?.wait()
    })
}

static HF_CODE: Mutex<Option<hf::Device>> = Mutex::new(None);

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_hfCode<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, saved: JString<'l>) -> jstring {
    let v = parse(&s(&mut env, &saved));
    reply(&mut env, || {
        let d = hf::Device::start(&v)?;
        let out = json!({ "url": d.url, "code": d.user_code });
        *HF_CODE.lock().map_err(|_| "Sesi login rusak.")? = Some(d);
        Ok(out)
    })
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_hfCodeWait<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>) -> jstring {
    reply(&mut env, || {
        let d = HF_CODE.lock().map_err(|_| "Sesi login rusak.")?.take();
        d.ok_or("Login belum dimulai.")?.wait()
    })
}

/// "" bila diterima, atau alasannya.
#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_loginPaste<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, url: JString<'l>) -> jstring {
    let u = s(&mut env, &url);
    reply(&mut env, || oauth::paste(&u).map(|_| json!({})))
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_loginCancel<'l>(_e: JNIEnv<'l>, _c: JClass<'l>) { hf::cancel(); }

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_blocked<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, app: JString<'l>) -> jni::sys::jboolean {
    agent::blocked(&s(&mut env, &app)) as jni::sys::jboolean
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_describe<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, obs: JString<'l>) -> jstring {
    let v = parse(&s(&mut env, &obs));
    env.new_string(agent::elements(&v)).map(|x| x.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_liveCheck<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, args: JString<'l>, obs: JString<'l>) -> jstring {
    let (a, o) = (parse(&s(&mut env, &args)), parse(&s(&mut env, &obs)));
    reply(&mut env, || agent::check(&a, &o))
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_liveOpen<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, key: JString<'l>, about: JString<'l>, words: JString<'l>, decide: jni::sys::jboolean, voice: JString<'l>, level: JString<'l>) -> jlong {
    let (k, a, w) = (s(&mut env, &key), s(&mut env, &about), s(&mut env, &words));
    let (v, t) = (s(&mut env, &voice), s(&mut env, &level));
    live::add(live::Live::open(&k, &a, &w, decide != 0, &v, &t))
}

/// kind: 0 suara, 1 gambar.
#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_liveSend<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong, kind: jni::sys::jint, data: JString<'l>) {
    let d = s(&mut env, &data);
    if let Some(l) = live::get(h) { if kind == 0 { l.audio(&d) } else { l.image(&d) } }
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_liveResult<'l>(mut env: JNIEnv<'l>, _c: JClass<'l>, h: jlong, id: JString<'l>, name: JString<'l>, result: JString<'l>) {
    let (i, n, r) = (s(&mut env, &id), s(&mut env, &name), s(&mut env, &result));
    if let Some(l) = live::get(h) { l.tool(&i, &n, &r); }
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_livePoll<'l>(env: JNIEnv<'l>, _c: JClass<'l>, h: jlong, ms: jni::sys::jint) -> jstring {
    let e = live::get(h).map_or(json!({"type": "closed", "text": ""}).to_string(), |l| l.poll(ms.max(0) as u64));
    env.new_string(e).map(|x| x.into_raw()).unwrap_or(std::ptr::null_mut())
}

#[no_mangle]
pub extern "system" fn Java_id_terjun_agent_Native_liveClose<'l>(_e: JNIEnv<'l>, _c: JClass<'l>, h: jlong) { live::remove(h); }
