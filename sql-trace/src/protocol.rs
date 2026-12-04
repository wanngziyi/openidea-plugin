use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::path::Path;

#[derive(Clone, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SessionDescriptor {
    pub protocol_version: u32,
    pub agent_version: String,
    pub session_id: String,
    pub pid: String,
    pub started_at: String,
    pub working_directory: String,
    pub port: u16,
    pub auth_token: String,
}

impl SessionDescriptor {
    pub fn valid(&self) -> bool {
        self.protocol_version == 1
            && !self.session_id.is_empty()
            && self.session_id.len() <= 64
            && self
                .session_id
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || c == '-')
            && self.port != 0
            && self.auth_token.len() == 64
            && self.auth_token.chars().all(|c| c.is_ascii_hexdigit())
            && Path::new(&self.working_directory).is_absolute()
    }

    pub fn belongs_to(&self, project: &str, projects: &[String]) -> bool {
        let cwd = Path::new(&self.working_directory);
        if !cwd.starts_with(project) {
            return false;
        }
        !projects.iter().any(|other| {
            other != project && Path::new(other).starts_with(project) && cwd.starts_with(other)
        })
    }
}

#[derive(Clone, Default, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Parameter {
    pub index: u32,
    #[serde(default)]
    pub setter: String,
    #[serde(default)]
    pub kind: String,
    #[serde(default)]
    pub value: Value,
    #[serde(default)]
    pub jdbc_type: Option<Value>,
    #[serde(default)]
    pub target_jdbc_type: Option<i32>,
    #[serde(default)]
    pub timezone: Option<String>,
    #[serde(default)]
    pub truncated: bool,
    #[serde(default)]
    pub scale_or_length: Option<i32>,
    #[serde(default)]
    pub capture_warnings: Vec<String>,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct BatchItem {
    pub sql_template: String,
    #[serde(default)]
    pub parameters: Vec<Parameter>,
    #[serde(default)]
    pub result: Option<String>,
    #[serde(default)]
    pub capture_truncated: bool,
}

#[derive(Clone, Debug, Deserialize, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Execution {
    pub session_id: String,
    pub seq: String,
    pub execution_id: String,
    pub statement_id: String,
    pub database: String,
    pub operation: String,
    pub started_at: String,
    pub duration_nanos: String,
    pub thread_id: String,
    pub sql_template: String,
    #[serde(default)]
    pub parameters: Vec<Parameter>,
    #[serde(default)]
    pub batch: Option<Vec<BatchItem>>,
    pub outcome: String,
    #[serde(default)]
    pub affected_rows: Option<String>,
    #[serde(default)]
    pub error: Option<Value>,
    #[serde(default)]
    pub capture_warnings: Vec<String>,
    #[serde(default)]
    pub no_backslash_escapes: Option<bool>,
    #[serde(default)]
    pub capture_truncated: bool,
    #[serde(default)]
    pub source: Option<Value>,
}

#[cfg(test)]
mod tests {
    use super::*;

    fn descriptor() -> SessionDescriptor {
        SessionDescriptor {
            protocol_version: 1,
            agent_version: "0.1.0".into(),
            session_id: "session-123".into(),
            pid: "123".into(),
            started_at: "2026-12-03T10:00:00Z".into(),
            working_directory: "/projects/app/module".into(),
            port: 10000,
            auth_token: "a".repeat(64),
        }
    }

    #[test]
    fn reject_invalid_session_and_port() {
        let mut d = descriptor();
        assert!(d.valid());
        d.session_id = "../escape".into();
        assert!(!d.valid());
        d = descriptor();
        d.port = 0;
        assert!(!d.valid());
    }

    #[test]
    fn project_membership_is_path_based_and_deepest() {
        let d = descriptor();
        assert!(d.belongs_to("/projects/app", &[]));
        assert!(!d.belongs_to("/projects/ap", &[]));
        assert!(!d.belongs_to("/projects/app", &["/projects/app/module".into()]));
        assert!(d.belongs_to("/projects/app/module", &["/projects/app".into()]));
    }

    #[test]
    fn token_is_never_serialized_by_descriptor() {
        // 描述文件故意不实现Serialize，面板只能得到手工选择的安全字段。
        assert_eq!(descriptor().auth_token.len(), 64);
    }
}
