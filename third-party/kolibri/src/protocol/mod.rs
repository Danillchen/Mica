pub mod codec;
pub mod compress;
pub mod framing;
mod packet;
pub const HEADER: usize = 10;
pub const MAX_PACKET: usize = 65536;
pub const MAX_BODY: usize = MAX_PACKET - HEADER;
#[derive(Debug)]
pub struct Error;

