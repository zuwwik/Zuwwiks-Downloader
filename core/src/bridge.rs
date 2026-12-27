use crate::{Config, Engine};
use serde_json::{json, Value};
use std::ffi::{c_char, CStr, CString};

fn result(engine: &Engine, input: &str) -> String {
    let response = serde_json::from_str::<Value>(input)
        .map_err(|e| e.to_string())
        .and_then(|request| engine.request(&request));
    match response {
        Ok(value) => json!({"ok": true, "value": value}).to_string(),
        Err(error) => json!({"ok": false, "error": error}).to_string(),
    }
}

fn open(config: &str) -> Result<Engine, String> {
    let config = serde_json::from_str::<Config>(config).map_err(|e| e.to_string())?;
    Engine::open(config)
}

fn into_c(value: String) -> *mut c_char {
    CString::new(value)
        .expect("JSON contains no raw NUL")
        .into_raw()
}

#[no_mangle]
pub unsafe extern "C" fn zuwwiks_open(
    config: *const c_char,
    error: *mut *mut c_char,
) -> *mut Engine {
    let outcome = CStr::from_ptr(config)
        .to_str()
        .map_err(|e| e.to_string())
        .and_then(open);
    match outcome {
        Ok(engine) => Box::into_raw(Box::new(engine)),
        Err(message) => {
            if !error.is_null() {
                *error = into_c(message.replace('\0', ""));
            }
            std::ptr::null_mut()
        }
    }
}

#[no_mangle]
pub unsafe extern "C" fn zuwwiks_request(
    engine: *const Engine,
    request: *const c_char,
) -> *mut c_char {
    let response = match CStr::from_ptr(request).to_str() {
        Ok(input) => result(&*engine, input),
        Err(error) => json!({"ok": false, "error": error.to_string()}).to_string(),
    };
    into_c(response)
}

#[no_mangle]
pub unsafe extern "C" fn zuwwiks_free(value: *mut c_char) {
    if !value.is_null() {
        drop(CString::from_raw(value));
    }
}

#[no_mangle]
pub unsafe extern "C" fn zuwwiks_close(engine: *mut Engine) {
    if !engine.is_null() {
        drop(Box::from_raw(engine));
    }
}

#[cfg(target_os = "android")]
mod android {
    use super::*;
    use jni::{
        objects::{JClass, JString},
        sys::{jlong, jstring},
        JNIEnv,
    };

    #[no_mangle]
    pub extern "system" fn Java_com_zuwwiks_downloader_NativeCore_open(
        mut env: JNIEnv,
        _: JClass,
        config: JString,
    ) -> jlong {
        let input = match env.get_string(&config) {
            Ok(value) => String::from(value),
            Err(_) => return 0,
        };
        match open(&input) {
            Ok(engine) => Box::into_raw(Box::new(engine)) as jlong,
            Err(error) => {
                let _ = env.throw_new("java/lang/IllegalStateException", error);
                0
            }
        }
    }

    #[no_mangle]
    pub extern "system" fn Java_com_zuwwiks_downloader_NativeCore_request(
        mut env: JNIEnv,
        _: JClass,
        handle: jlong,
        request: JString,
    ) -> jstring {
        let input = match env.get_string(&request) {
            Ok(value) => String::from(value),
            Err(_) => return std::ptr::null_mut(),
        };
        let response = if handle == 0 {
            json!({"ok": false, "error": "Core unavailable"}).to_string()
        } else {
            result(unsafe { &*(handle as *const Engine) }, &input)
        };
        env.new_string(response)
            .map_or(std::ptr::null_mut(), |value| value.into_raw())
    }

    #[no_mangle]
    pub extern "system" fn Java_com_zuwwiks_downloader_NativeCore_close(
        _: JNIEnv,
        _: JClass,
        handle: jlong,
    ) {
        if handle != 0 {
            unsafe {
                drop(Box::from_raw(handle as *mut Engine));
            }
        }
    }
}
