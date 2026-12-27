pub mod archive;
pub mod decoder;
pub mod error;

pub use decoder::{
    DecodeBudget, StreamingJfrDecoder, decode_bytes, decode_reader, inspect_chunk_header,
    ticks_to_rel_ns,
};
pub use error::DecodeError;
pub use jfr::chunk::{ChunkHeader, HEADER_SIZE};
