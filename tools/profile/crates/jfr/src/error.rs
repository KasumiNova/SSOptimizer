use std::fmt;

#[derive(Debug, Clone)]
pub enum DecodeError {
    Io(String),
    BadMagic { offset: u64 },
    UnsupportedVersion { major: u16, minor: u16, offset: u64 },
    Truncated { what: &'static str, offset: u64 },
    Corrupt { detail: String, offset: u64 },
    ResourceLimit { stage: &'static str, detail: String, processed_chunks: u32 },
}

impl fmt::Display for DecodeError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            DecodeError::Io(msg) => write!(f, "I/O error: {msg}"),
            DecodeError::BadMagic { offset } => write!(f, "invalid JFR magic at offset {offset}"),
            DecodeError::UnsupportedVersion { major, minor, offset } => {
                write!(f, "unsupported JFR version {major}.{minor} at offset {offset}")
            }
            DecodeError::Truncated { what, offset } => {
                write!(f, "truncated JFR data ({what}) at offset {offset}")
            }
            DecodeError::Corrupt { detail, offset } => {
                write!(f, "corrupt JFR data at offset {offset}: {detail}")
            }
            DecodeError::ResourceLimit {
                stage,
                detail,
                processed_chunks,
            } => write!(
                f,
                "resource limit exceeded during {stage} after {processed_chunks} chunk(s): {detail}"
            ),
        }
    }
}

impl std::error::Error for DecodeError {}

impl From<std::io::Error> for DecodeError {
    fn from(value: std::io::Error) -> Self {
        DecodeError::Io(value.to_string())
    }
}

pub fn map_jfr_error(err: jfr::Error, chunk_offset: u64) -> DecodeError {
    match err {
        jfr::Error::Io(e) => DecodeError::Io(e.to_string()),
        jfr::Error::BadMagic => DecodeError::BadMagic { offset: chunk_offset },
        jfr::Error::UnsupportedVersion { major, minor } => DecodeError::UnsupportedVersion {
            major,
            minor,
            offset: chunk_offset,
        },
        jfr::Error::Truncated { what, at } => DecodeError::Truncated {
            what,
            offset: chunk_offset.saturating_add(at),
        },
        jfr::Error::Corrupt { what, at } => DecodeError::Corrupt {
            detail: what.to_owned(),
            offset: chunk_offset.saturating_add(at),
        },
        other => DecodeError::Corrupt {
            detail: other.to_string(),
            offset: chunk_offset,
        },
    }
}
