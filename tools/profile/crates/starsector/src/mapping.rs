use flate2::read::GzDecoder;
use sha2::{Digest, Sha256};
use sso_profile_core::stats::SymbolDisplayMode;
use std::collections::{HashMap, HashSet};
use std::io::Read;

const MAX_DECOMPRESSED_MAPPING_BYTES: u64 = 128 * 1024 * 1024;
const SANITIZED_PREFIX: &str = "$sso$";

#[derive(Debug, Clone)]
pub struct MappingError(pub String);

impl std::fmt::Display for MappingError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for MappingError {}

/// 与 Java 侧 `JvmMemberNames.isInvalid` 保持完全一致的判定逻辑。
pub fn is_invalid_jvm_member_name(name: &str, is_method: bool) -> bool {
    if name.is_empty() {
        return true;
    }
    if is_method && (name == "<init>" || name == "<clinit>") {
        return false;
    }
    name.bytes().any(|b| {
        matches!(b, b'.' | b';' | b'[' | b'/') || (is_method && matches!(b, b'<' | b'>'))
    })
}

/// 与 Java 侧 `JvmMemberNames.sanitize` 保持完全一致的规范化编码：非法名称编码为 `"$sso$" + sha256Hex(name)`。
pub fn sanitize_jvm_member_name(name: &str, is_method: bool) -> String {
    if !is_invalid_jvm_member_name(name, is_method) {
        return name.to_owned();
    }
    let mut hasher = Sha256::new();
    hasher.update(name.as_bytes());
    let digest = hasher.finalize();
    let mut hex = String::with_capacity(SANITIZED_PREFIX.len() + 64);
    hex.push_str(SANITIZED_PREFIX);
    for b in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut hex, "{b:02x}");
    }
    hex
}

#[derive(Debug, Clone, PartialEq, Eq, Hash)]
struct MethodMapKey {
    owner: String,
    name: String,
    descriptor: String,
}

#[derive(Debug, Default, Clone)]
pub struct TinyMapping {
    pub class_obf_to_named: HashMap<String, String>,
    method_obf_to_named: HashMap<MethodMapKey, String>,
    ambiguous_methods: HashSet<MethodMapKey>,
}

impl TinyMapping {
    pub fn from_bytes(bytes: &[u8]) -> Result<Self, MappingError> {
        if bytes.len() >= 2 && bytes[0] == 0x1f && bytes[1] == 0x8b {
            let gz = GzDecoder::new(bytes);
            let mut limited = gz.take(MAX_DECOMPRESSED_MAPPING_BYTES + 1);
            let mut out = Vec::new();
            limited
                .read_to_end(&mut out)
                .map_err(|e| MappingError(format!("failed to decompress gzip mapping: {e}")))?;
            if (out.len() as u64) > MAX_DECOMPRESSED_MAPPING_BYTES {
                return Err(MappingError(format!(
                    "mapping exceeds decompressed limit of {MAX_DECOMPRESSED_MAPPING_BYTES} bytes"
                )));
            }
            let text = String::from_utf8(out)
                .map_err(|e| MappingError(format!("mapping is not valid UTF-8: {e}")))?;
            Self::parse_tiny_v2(&text)
        } else {
            if (bytes.len() as u64) > MAX_DECOMPRESSED_MAPPING_BYTES {
                return Err(MappingError(format!(
                    "mapping exceeds size limit of {MAX_DECOMPRESSED_MAPPING_BYTES} bytes"
                )));
            }
            let text = std::str::from_utf8(bytes)
                .map_err(|e| MappingError(format!("mapping is not valid UTF-8: {e}")))?;
            Self::parse_tiny_v2(text)
        }
    }

    pub fn parse_tiny_v2(text: &str) -> Result<Self, MappingError> {
        let mut lines = text.lines();
        let Some(header) = lines.next() else {
            return Err(MappingError("empty mapping file".to_owned()));
        };
        let header = header.trim_end_matches('\r');
        let cols: Vec<&str> = header.split('\t').collect();
        if cols.len() < 5 || cols[0] != "tiny" || cols[1] != "2" {
            return Err(MappingError(format!("expected Tiny v2 header, got: {header}")));
        }
        let namespaces = &cols[3..];
        let obf_idx = namespaces
            .iter()
            .position(|&ns| ns == "obf")
            .ok_or_else(|| MappingError("Tiny v2 mapping missing 'obf' namespace".to_owned()))?;
        let named_idx = namespaces
            .iter()
            .position(|&ns| ns == "named")
            .ok_or_else(|| MappingError("Tiny v2 mapping missing 'named' namespace".to_owned()))?;

        let mut escaped_names = false;
        let mut mapping = TinyMapping::default();
        let mut current_obf_class: Option<String> = None;

        for raw_line in lines {
            let line = raw_line.trim_end_matches('\r');
            if line.is_empty() {
                continue;
            }
            if let Some(rest) = line.strip_prefix('\t') {
                if current_obf_class.is_none() {
                    if rest == "escaped-names" {
                        escaped_names = true;
                    }
                    continue;
                }
                // 类成员行：\tm\t<desc>\t<ns0>\t<ns1>...
                if let Some(m_rest) = rest.strip_prefix("m\t") {
                    let parts: Vec<&str> = m_rest.split('\t').collect();
                    if parts.len() > obf_idx.max(named_idx) + 1 {
                        let desc = unescape_if(parts[0], escaped_names);
                        let obf_name = unescape_if(parts[1 + obf_idx], escaped_names);
                        let named_name = unescape_if(parts[1 + named_idx], escaped_names);
                        let owner = current_obf_class.as_ref().unwrap().clone();
                        let resolved = if named_name.is_empty() {
                            obf_name.clone()
                        } else {
                            named_name
                        };
                        mapping.insert_method(owner.clone(), obf_name.clone(), desc.clone(), resolved.clone());
                        // 若 obf 名非法，额外登记 `$sso$<sha256>` 规范化别名键，覆盖 obf 运行时。
                        if is_invalid_jvm_member_name(&obf_name, true) {
                            let sanitized = sanitize_jvm_member_name(&obf_name, true);
                            mapping.insert_method(owner, sanitized, desc, resolved);
                        }
                    }
                }
                continue;
            }

            if let Some(c_rest) = line.strip_prefix("c\t") {
                let parts: Vec<&str> = c_rest.split('\t').collect();
                if parts.len() > obf_idx.max(named_idx) {
                    let obf_cls = unescape_if(parts[obf_idx], escaped_names);
                    let named_cls = unescape_if(parts[named_idx], escaped_names);
                    let resolved = if named_cls.is_empty() {
                        obf_cls.clone()
                    } else {
                        named_cls
                    };
                    mapping.class_obf_to_named.insert(obf_cls.clone(), resolved);
                    current_obf_class = Some(obf_cls);
                } else {
                    current_obf_class = None;
                }
            } else {
                current_obf_class = None;
            }
        }

        Ok(mapping)
    }

    fn insert_method(&mut self, owner: String, name: String, descriptor: String, named: String) {
        let key = MethodMapKey {
            owner,
            name,
            descriptor,
        };
        if let Some(existing) = self.method_obf_to_named.get(&key) {
            if existing != &named {
                self.ambiguous_methods.insert(key);
            }
        } else {
            self.method_obf_to_named.insert(key, named);
        }
    }

    pub fn remap_descriptor(&self, desc: &str) -> String {
        let mut out = String::with_capacity(desc.len());
        let mut rest = desc;
        while let Some(ch) = rest.chars().next() {
            if ch == 'L' {
                if let Some(rel_semi) = rest[1..].find(';') {
                    let internal = &rest[1..1 + rel_semi];
                    out.push('L');
                    if let Some(mapped) = self.class_obf_to_named.get(internal) {
                        out.push_str(mapped);
                    } else {
                        out.push_str(internal);
                    }
                    out.push(';');
                    rest = &rest[1 + rel_semi + 1..];
                    continue;
                }
            }
            out.push(ch);
            rest = &rest[ch.len_utf8()..];
        }
        out
    }

    /// 返回 `(mapped_owner, mapped_name, mapped_desc, did_map, is_ambiguous)`。
    pub fn resolve_method(
        &self,
        raw_owner: &str,
        raw_name: &str,
        raw_desc: &str,
        recording_is_named: bool,
    ) -> (String, String, String, bool, bool) {
        let owner_internal = raw_owner.replace('.', "/");
        if recording_is_named {
            return (
                owner_internal,
                raw_name.to_owned(),
                raw_desc.to_owned(),
                false,
                false,
            );
        }

        let mapped_owner = self
            .class_obf_to_named
            .get(&owner_internal)
            .cloned()
            .unwrap_or_else(|| owner_internal.clone());
        let owner_changed = mapped_owner != owner_internal;

        let key = MethodMapKey {
            owner: owner_internal.clone(),
            name: raw_name.to_owned(),
            descriptor: raw_desc.to_owned(),
        };
        if self.ambiguous_methods.contains(&key) {
            return (
                owner_internal,
                raw_name.to_owned(),
                raw_desc.to_owned(),
                false,
                true,
            );
        }
        let mapped_name = self
            .method_obf_to_named
            .get(&key)
            .cloned()
            .unwrap_or_else(|| raw_name.to_owned());
        let name_changed = mapped_name != raw_name;
        let mapped_desc = self.remap_descriptor(raw_desc);
        let desc_changed = mapped_desc != raw_desc;
        let did_map = owner_changed || name_changed || desc_changed;
        (mapped_owner, mapped_name, mapped_desc, did_map, false)
    }

    pub fn format_display(
        mode: SymbolDisplayMode,
        raw_owner: &str,
        raw_name: &str,
        raw_desc: &str,
        mapped_owner: &str,
        mapped_name: &str,
        mapped_desc: &str,
        did_map: bool,
    ) -> String {
        // async-profiler 的 JVM stub 和原生符号没有所属 Java 类。
        if raw_owner.is_empty() && !raw_name.is_empty() {
            return raw_name.to_owned();
        }
        let raw_dotted = raw_owner.replace('/', ".");
        let raw_full = format!("{raw_dotted}.{raw_name}{raw_desc}");
        if !did_map || mode == SymbolDisplayMode::Raw {
            return raw_full;
        }
        let mapped_dotted = mapped_owner.replace('/', ".");
        let mapped_full = format!("{mapped_dotted}.{mapped_name}{mapped_desc}");
        match mode {
            SymbolDisplayMode::Raw => raw_full,
            SymbolDisplayMode::Named => mapped_full,
            SymbolDisplayMode::Both => format!("{mapped_full} [{raw_full}]"),
        }
    }
}

fn unescape_if(s: &str, escaped: bool) -> String {
    if !escaped || !s.contains('\\') {
        return s.to_owned();
    }
    let mut out = String::with_capacity(s.len());
    let mut chars = s.chars();
    while let Some(c) = chars.next() {
        if c == '\\' {
            match chars.next() {
                Some('\\') => out.push('\\'),
                Some('n') => out.push('\n'),
                Some('r') => out.push('\r'),
                Some('t') => out.push('\t'),
                Some('0') => out.push('\0'),
                Some(other) => {
                    out.push('\\');
                    out.push(other);
                }
                None => out.push('\\'),
            }
        } else {
            out.push(c);
        }
    }
    out
}
