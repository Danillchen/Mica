pub mod codec;
pub mod compress;
pub mod framing;
mod packet;
pub const HEADER: usize = 10;
pub const MAX_PACKET: usize = 16 * 1024 * 1024;
// Wire frames use a 24-bit length. Normalized JNI replies use a full u32.
pub const MAX_BODY: usize = 32 * 1024 * 1024;
#[derive(Debug)]
pub struct Error;

