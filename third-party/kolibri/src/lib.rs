mod protocol;
mod diagnostic;
use diagnostic::{Trace, io_reason};

use jni::{JNIEnv, objects::{JByteArray, JObject}, sys::{jbyteArray, jint, jlong}};
use std::{collections::HashMap, sync::{Arc, Mutex, OnceLock, atomic::{AtomicI64, Ordering}}, time::Duration};
use tokio::{io::{AsyncWriteExt, ReadHalf, WriteHalf}, net::TcpStream, runtime::Runtime, sync::{Mutex as AsyncMutex, OnceCell, watch}, time::timeout};
use tokio_rustls::{TlsConnector, client::TlsStream, rustls::{ClientConfig, RootCertStore, pki_types::ServerName}};

const HOST: &str = "api2.oneme.ru";
const DEADLINE: Duration = Duration::from_secs(10);
type Stream = TlsStream<TcpStream>;
struct Session {
    cancelled: watch::Sender<bool>,
    input: OnceCell<AsyncMutex<ReadHalf<Stream>>>,
    output: OnceCell<AsyncMutex<WriteHalf<Stream>>>,
    trace: Trace,
    started: std::sync::atomic::AtomicBool,
}
static REGISTRY: OnceLock<Mutex<HashMap<i64, Arc<Session>>>> = OnceLock::new();
static RUNTIME: OnceLock<Runtime> = OnceLock::new();
static NEXT: AtomicI64 = AtomicI64::new(1);

fn registry() -> &'static Mutex<HashMap<i64, Arc<Session>>> { REGISTRY.get_or_init(Default::default) }
fn session(id: i64) -> Option<Arc<Session>> { registry().lock().ok()?.get(&id).cloned() }

async fn cancellable<T>(s: &Session, work: impl std::future::Future<Output = Option<T>>) -> Option<T> {
    let mut signal = s.cancelled.subscribe();
    if *signal.borrow() { return None; }
    tokio::select! { biased; _ = signal.changed() => None, result = work => result }
}

#[no_mangle]
pub extern "system" fn Java_mica_network_KolibriNative_create(_: JNIEnv, _: JObject) -> jlong {
    if RUNTIME.get().is_none() {
        let Ok(rt) = tokio::runtime::Builder::new_multi_thread().worker_threads(2).enable_all().build() else { return 0 };
        let _ = RUNTIME.set(rt);
    }
    let Ok(mut entries) = registry().lock() else { return 0 };
    if !entries.is_empty() { return 0; }
    let Ok(id) = NEXT.try_update(Ordering::Relaxed, Ordering::Relaxed, |n| n.checked_add(1)) else { return 0 };
    entries.insert(id, Arc::new(Session { cancelled: watch::channel(false).0, input: OnceCell::new(), output: OnceCell::new(), trace: Trace::default(), started: false.into() }));
    id
}

#[no_mangle]
pub extern "system" fn Java_mica_network_KolibriNative_connect(_: JNIEnv, _: JObject, id: jlong) -> jint {
    let mut roots = RootCertStore { roots: webpki_roots::TLS_SERVER_ROOTS.to_vec() };
    if roots.add(tokio_rustls::rustls::pki_types::CertificateDer::from(include_bytes!("../../../trust/russian-root.der").as_slice())).is_err() {
        if let Some(s) = session(id) { s.trace.note("CERTIFICATE.ROOT_PARSE_FAILED"); }
        return 0;
    }
    connect(id, HOST, 443, roots)
}

// This entry point is absent from the release DLL.
#[cfg(feature = "loopback-check")]
#[no_mangle]
pub extern "system" fn Java_mica_network_LoopbackNative_connect(env: JNIEnv, _: JObject, id: jlong, port: jint, cert: JByteArray) -> jint {
    if !(1..=65535).contains(&port) || !matches!(env.get_array_length(&cert), Ok(1..=8192)) { return 0; }
    let Ok(der) = env.convert_byte_array(cert) else { return 0 };
    let mut roots = RootCertStore::empty();
    if roots.add(tokio_rustls::rustls::pki_types::CertificateDer::from(der)).is_err() { return 0; }
    connect(id, "127.0.0.1", port as u16, roots)
}

fn connect(id: jlong, host: &'static str, port: u16, roots: RootCertStore) -> jint {
    let Some(s) = session(id) else { return 0 };
    if s.started.swap(true, Ordering::AcqRel) { return 0; }
    let result = RUNTIME.get().unwrap().block_on(cancellable(&s, async {
        timeout(DEADLINE, async {
            let cfg = ClientConfig::builder().with_root_certificates(roots).with_no_client_auth();
            s.trace.note("DNS.START");
            let addr = tokio::net::lookup_host((host,port)).await.map_err(|e| s.trace.note(io_reason("DNS",&e))).ok()?.next().or_else(|| {s.trace.note("DNS.EMPTY"); None})?;
            s.trace.note("DNS.OK");
            let tcp = TcpStream::connect(addr).await.map_err(|e| s.trace.note(io_reason("TCP",&e))).ok()?;
            s.trace.note("TCP.OK");
            let tls = TlsConnector::from(Arc::new(cfg)).connect(ServerName::try_from(host).ok()?, tcp).await.map_err(|e| s.trace.note(io_reason("TLS",&e))).ok()?;
            s.trace.note("CERTIFICATE.OK");
            s.trace.note("TLS.OK");
            let (read,write) = tokio::io::split(tls);
            s.input.set(AsyncMutex::new(read)).ok()?;
            s.output.set(AsyncMutex::new(write)).ok()?;
            Some(())
        }).await.map_err(|_| s.trace.note("CONNECT.TIMEOUT")).ok().flatten()
    }));
    i32::from(result.is_some())
}

#[no_mangle]
pub extern "system" fn Java_mica_network_KolibriNative_send(env: JNIEnv, _: JObject, id: jlong, bytes: JByteArray) -> jint {
    let Some(s) = session(id) else { return 0 };
    if !matches!(env.get_array_length(&bytes), Ok(10..=65536)) { return 0; }
    let Ok(frame) = env.convert_byte_array(bytes) else { return 0 };
    let Ok(frame) = protocol::codec::outgoing(&frame) else { s.trace.note("SEND.INVALID_FRAME"); return 0 };
    let sent = RUNTIME.get().unwrap().block_on(cancellable(&s, async {
        let mut writer = s.output.get()?.lock().await;
        timeout(DEADLINE, writer.write_all(&frame)).await.map_err(|_| s.trace.note("SEND.TIMEOUT")).ok()?.map_err(|e| s.trace.note(io_reason("SEND",&e))).ok()?;
        s.trace.note("SEND.OK");
        Some(())
    }));
    i32::from(sent.is_some())
}

#[no_mangle]
pub extern "system" fn Java_mica_network_KolibriNative_receive(env: JNIEnv, _: JObject, id: jlong) -> jbyteArray {
    let Some(s) = session(id) else { return std::ptr::null_mut() };
    let frame = RUNTIME.get().unwrap().block_on(cancellable(&s, async {
        let mut reader = s.input.get()?.lock().await;
        protocol::framing::read(&mut *reader, &s.trace).await.ok()
    }));
    frame.and_then(|bytes| env.byte_array_from_slice(&bytes).ok()).map_or(std::ptr::null_mut(), |a| a.into_raw())
}

#[no_mangle]
pub extern "system" fn Java_mica_network_KolibriNative_close(_: JNIEnv, _: JObject, id: jlong) {
    if let Ok(mut entries) = registry().lock() {
        if let Some(s) = entries.remove(&id) { s.cancelled.send_replace(true); }
    }
}
#[no_mangle]
pub extern "system" fn Java_mica_network_KolibriNative_diagnostic(env: JNIEnv, _: JObject, id: jlong) -> jni::sys::jstring {
    let text = session(id).map_or_else(|| "SESSION.CLOSED".to_string(), |s| s.trace.snapshot());
    env.new_string(text).map_or(std::ptr::null_mut(), |v| v.into_raw())
}
#[cfg(test)]
mod tests {
    use super::protocol::{codec,compress,framing};
    #[test]
    fn rejects_unbounded_or_partial_frames() {
        assert!(framing::size(&[10,1,0,0,0,0,0,255,255,255]).is_err());
        assert!(framing::size(&[10,1,0,0,0,0,0,1,0,0]).is_ok());
        assert!(codec::normalize(&[10,1,0,0,0,0,0,0,0,1]).is_err());
        let packet = |body: &[u8]| {
            let mut p = vec![10,1,0,1,0,6];
            p.extend_from_slice(&(body.len() as u32).to_be_bytes());
            p.extend_from_slice(body);
            p
        };
        assert!(codec::normalize(&packet(&[0xdc,1,1])).is_err());
        assert!(codec::normalize(&packet(&[0x91;20])).is_err());
        assert!(codec::normalize(&packet(&[0xc0,0xc0])).is_err());
        assert!(codec::normalize(&packet(&[0x81,0xa1,97,1])).is_ok());
    }
    #[test]
    fn enforces_expansion_limits() {
        let valid = vec![1u8; 1024 * 1024];
        assert_eq!(compress::decompress(&lz4_flex::block::compress(&valid)).unwrap(), valid);
        let input = vec![1u8; super::protocol::MAX_BODY + 1];
        assert!(compress::decompress(&lz4_flex::block::compress(&input)).is_err());
        let z = zstd::stream::encode_all(input.as_slice(),1).unwrap();
        assert!(compress::decompress(&z).is_err());
        assert!(compress::decompress(&[4,0x22,0x4d,0x18,0x60,0x40,0]).is_err());
    }
}




#[cfg(test)]
mod roundtrip_checks {
    use super::protocol::{codec, compress};
    use std::io::Write;

    #[test]
    fn all_supported_formats_roundtrip() {
        let body = vec![42; 2048];
        let mut encoder = lz4_flex::frame::FrameEncoder::new(Vec::new());
        encoder.write_all(&body).unwrap();
        let frame = encoder.finish().unwrap();
        for encoded in [lz4_flex::block::compress(&body), frame.clone(),
                        zstd::bulk::compress(&body, 1).unwrap()] {
            assert_eq!(compress::decompress(&encoded).expect(match encoded.get(..4) {
                Some([4, 0x22, 0x4d, 0x18]) => "LZ4 frame", Some([0x28,0xb5,0x2f,0xfd]) => "Zstd frame", _ => "LZ4 block"
            }), body);
        }
        assert!(compress::decompress(&frame[..frame.len()-1]).is_err());
        let mut packet = vec![10,0,0,1,0,41,0,0,8,3,0xc5,8,0];
        packet.extend(body);
        let compressed = codec::outgoing(&packet).unwrap();
        assert_ne!(compressed[6], 0);
        assert_eq!(codec::normalize(&compressed).unwrap(), packet);
    }
}
