//! 精确类归属。只保留本录制实际出现的方法所有者，符号显示映射不参与归属判断。
use crate::model::{MethodId, Recording, StringId};
use serde::Deserialize;
use std::collections::HashMap;

#[derive(Debug, Deserialize)]
pub struct ModClasses {
    pub id: String,
    pub name: String,
    pub classes: Vec<String>,
}

#[derive(Debug, Clone, Default)]
pub struct ModIndex {
    /// 清单中的模组标识与显示名称，每个 ID 仅保留一次。
    pub names: HashMap<String, String>,
    /// 键是录制中原始 owner 的驻留字符串 ID。未命中、冲突和原版保留类均不入表。
    owners: HashMap<StringId, String>,
}

impl ModIndex {
    pub fn matched_class_count(&self) -> usize {
        self.owners.len()
    }
}

impl Recording {
    pub fn method_mod(&self, method: MethodId) -> Option<(&str, &str)> {
        let owner = self.methods.get(method as usize)?.owner;
        let id = self.mod_index.owners.get(&owner)?;
        Some((id, self.mod_index.names.get(id)?))
    }

    /// 本地清单仅用于未记录类来源的输入。已记录的来源不能被本机其他版本覆盖。
    pub fn apply_mod_index(&mut self, entries: Vec<ModClasses>) -> Result<(), String> {
        if self.event_type_counts.contains_key("sso.ModClass") {
            return Err("recording contains an embedded mod class index".into());
        }
        self.index_classes(entries, false)
    }

    /// 宿主提供挂载归属，包含不出现在游戏启用清单中的 SSO 扩展。
    pub fn index_recorded_classes(&mut self, entries: Vec<ModClasses>) -> Result<(), String> {
        self.index_classes(entries, true)
    }

    fn index_classes(&mut self, entries: Vec<ModClasses>, embedded: bool) -> Result<(), String> {
        let mut recorded: HashMap<_, _> = self
            .mod_sources
            .iter()
            .map(|source| (source.mod_id.as_str(), source.mod_name.as_str()))
            .collect();
        // Environment 摘要可能按长度截断。只有缺少逐模组事件时才使用明确列出的 ID。
        if recorded.is_empty() {
            if let Some(environment) = &self.environment {
                for token in environment.mods_summary.split(',') {
                    if let Some((id, _)) = token.split_once('@') {
                        recorded.insert(id, "");
                    }
                }
            }
        }
        let restrict_to_enabled = !embedded && (self.environment.is_some() || !recorded.is_empty());
        let mut index = ModIndex::default();
        let mut owners = HashMap::new();
        for method in self.methods.iter().skip(1) {
            let name = self.strings.get(method.owner);
            if !name.is_empty() {
                owners.insert(name, method.owner);
            }
        }
        let mut claims = HashMap::<StringId, Option<String>>::new();
        for entry in entries {
            let reserved = entry.id.is_empty();
            if reserved != entry.name.is_empty()
                || (!reserved && (entry.id.trim().is_empty() || entry.name.trim().is_empty()))
            {
                return Err(
                    "mod id and name must both be nonempty, or both empty for game classes".into(),
                );
            }
            if !reserved {
                let name = match recorded.get(entry.id.as_str()) {
                    None if restrict_to_enabled => continue,
                    Some(name) if !name.trim().is_empty() => *name,
                    _ => &entry.name,
                };
                if entry.classes.is_empty() {
                    continue;
                }
                if index
                    .names
                    .entry(entry.id.clone())
                    .or_insert_with(|| name.to_owned())
                    != name
                {
                    return Err(format!("inconsistent names for mod '{}'", entry.id));
                }
            }
            for class in entry.classes {
                if class.is_empty()
                    || class.starts_with('/')
                    || class.ends_with('/')
                    || class.contains("//")
                    || class.contains(['.', ';', '[', '\\'])
                {
                    return Err(format!("invalid JVM internal class name '{class}'"));
                }
                let Some(&owner) = owners.get(class.as_str()) else {
                    continue;
                };
                // 同一模组多个 jar 可能重复列出该类。不同模组冲突或游戏保留后，不再恢复归属。
                claims
                    .entry(owner)
                    .and_modify(|existing| {
                        if existing.as_deref() != Some(&entry.id) {
                            *existing = None;
                        }
                    })
                    .or_insert_with(|| (!reserved).then(|| entry.id.clone()));
            }
        }
        index.owners = claims
            .into_iter()
            .filter_map(|(owner, claim)| claim.map(|id| (owner, id)))
            .collect();
        self.mod_index = index;
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::model::{EnvironmentMetadata, ModCodeSourceRecord, RecordingBuilder};

    fn entry(id: &str, name: &str, classes: &[&str]) -> ModClasses {
        ModClasses {
            id: id.into(),
            name: name.into(),
            classes: classes.iter().copied().map(str::to_owned).collect(),
        }
    }

    #[test]
    fn same_package_only_explicit_enabled_class_matches() {
        let mut b = RecordingBuilder::new("shared package", 0);
        let owned = b.intern_method("", "com/fs/Ship", "move", "()V");
        let nested = b.intern_method("", "com/fs/Ship$1", "run", "()V");
        let other = b.intern_method("", "com/fs/Other", "run", "()V");
        b.upsert_mod_source(ModCodeSourceRecord {
            mod_id: "alpha".into(),
            mod_name: "Recorded Alpha".into(),
            mod_version: "1".into(),
            jar_name: "alpha.jar".into(),
            package_prefixes: vec!["com.fs".into()],
        });
        let mut rec = b.finish();
        rec.apply_mod_index(vec![
            entry(
                "alpha",
                "Local Alpha",
                &["com/fs/Ship", "com/fs/NotInRecording"],
            ),
            entry("alpha", "Local Alpha", &["com/fs/Ship"]),
            entry("inactive", "Other", &["com/fs/Ship", "com/fs/Other"]),
        ])
        .unwrap();
        assert_eq!(rec.mod_index.names.len(), 1);
        assert_eq!(rec.mod_index.matched_class_count(), 1);
        assert_eq!(rec.method_mod(owned), Some(("alpha", "Recorded Alpha")));
        assert_eq!(rec.method_mod(nested), None);
        assert_eq!(rec.method_mod(other), None);
    }

    #[test]
    fn recorded_classes_include_host_extensions_and_reject_ambiguous_claims() {
        let mut b = RecordingBuilder::new("embedded", 0);
        let game_mod = b.intern_method("", "data/scripts/Ship", "run", "()V");
        let extension = b.intern_method("", "data/scripts/Render", "draw", "()V");
        let revoked = b.intern_method("", "data/scripts/Revoked", "run", "()V");
        let ambiguous = b.intern_method("", "data/scripts/Shared", "run", "()V");
        b.event_type_counts.insert("sso.ModClass".into(), 4);
        b.upsert_mod_source(ModCodeSourceRecord {
            mod_id: "ship".into(),
            mod_name: "Ship Pack".into(),
            mod_version: "1".into(),
            jar_name: "ship.jar".into(),
            package_prefixes: vec!["data.scripts".into()],
        });
        let mut rec = b.finish();
        rec.index_recorded_classes(vec![
            entry(
                "ship",
                "Ship Pack",
                &[
                    "data/scripts/Ship",
                    "data/scripts/Shared",
                    "data/scripts/Revoked",
                ],
            ),
            entry("", "", &["data/scripts/Revoked"]),
            entry(
                "sso:render",
                "Renderer",
                &["data/scripts/Render", "data/scripts/Shared"],
            ),
        ])
        .unwrap();
        assert_eq!(rec.method_mod(game_mod), Some(("ship", "Ship Pack")));
        assert_eq!(rec.method_mod(extension), Some(("sso:render", "Renderer")));
        assert_eq!(rec.method_mod(ambiguous), None);
        assert_eq!(rec.method_mod(revoked), None);
        assert!(rec.apply_mod_index(vec![]).is_err());
        assert_eq!(rec.mod_index.matched_class_count(), 2);
    }

    #[test]
    fn truncated_environment_only_grants_explicit_mod_ids() {
        let mut b = RecordingBuilder::new("environment only", 0);
        let owner = b.intern_method("", "example/Owner", "run", "()V");
        b.environment = Some(EnvironmentMetadata {
            session_id: 1,
            os_name: String::new(),
            os_arch: String::new(),
            cpu_cores: 1,
            cpu_model: None,
            java_version: String::new(),
            jvm_options: None,
            gl_vendor: String::new(),
            gl_renderer: String::new(),
            gl_version: String::new(),
            flare_tier: String::new(),
            driver_profile: None,
            shared_context_lock_active: None,
            process_affinity_mask: None,
            affinity_cores: None,
            process_priority: None,
            eco_qos: None,
            main_thread_priority: None,
            render_thread_priority: None,
            width_px: 0,
            height_px: 0,
            ui_scale: 1.,
            vsync: false,
            max_fps: 0,
            sso_flags_digest: String::new(),
            mod_count: 3,
            mod_list_sha256: String::new(),
            mods_summary: "alpha@1,beta@2".into(),
        });
        let mut rec = b.finish();
        rec.apply_mod_index(vec![
            entry("beta", "Listed", &["example/Owner"]),
            entry("bet", "Partial ID", &["example/Owner"]),
            entry("gamma", "Missing", &["example/Owner"]),
        ])
        .unwrap();
        assert_eq!(rec.mod_index.names.len(), 1);
        assert_eq!(rec.method_mod(owner), Some(("beta", "Listed")));
    }

    #[test]
    fn conflicting_or_game_classes_are_never_claimed_in_either_order() {
        let mut b = RecordingBuilder::new("conflicts", 0);
        let game = b.intern_method("", "Game", "a", "()V");
        let shared = b.intern_method("", "shared/Lib", "b", "()V");
        let unique = b.intern_method("", "Game$Custom", "c", "()V");
        let mut rec = b.finish();
        for reversed in [false, true] {
            let mut entries = vec![
                entry("one", "One", &["Game", "shared/Lib", "Game$Custom"]),
                entry("", "", &["Game"]),
                entry("two", "Two", &["shared/Lib"]),
                entry("one", "One", &["shared/Lib", "Game"]),
            ];
            if reversed {
                entries.reverse();
            }
            rec.apply_mod_index(entries).unwrap();
            assert_eq!(rec.mod_index.names.len(), 2);
            assert_eq!(rec.mod_index.matched_class_count(), 1);
            assert_eq!(rec.method_mod(game), None);
            assert_eq!(rec.method_mod(shared), None);
            assert_eq!(rec.method_mod(unique), Some(("one", "One")));
        }
        for invalid in [
            entry("", "One", &["Game"]),
            entry("one", "One", &["game.Foo"]),
            entry("one", "One", &["Game.class"]),
        ] {
            assert!(
                rec.apply_mod_index(vec![entry("two", "Two", &["Game"]), invalid])
                    .is_err()
            );
            assert_eq!(rec.method_mod(unique), Some(("one", "One")));
            assert_eq!(rec.method_mod(game), None);
        }
        rec.apply_mod_index(vec![]).unwrap();
        assert_eq!(rec.mod_index.matched_class_count(), 0);
        assert_eq!(rec.method_mod(unique), None);
    }
}
