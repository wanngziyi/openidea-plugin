use crate::protocol::{BatchItem, Execution, Parameter};
use serde::Serialize;
use serde_json::Value;
use std::collections::BTreeMap;

#[derive(Clone, Debug, Serialize)]
#[serde(rename_all = "camelCase")]
pub struct Rendered {
    pub sql: String,
    pub status: String,
    pub warnings: Vec<String>,
}

pub fn render_execution(execution: &Execution) -> Rendered {
    let mut rendered = if let Some(first) = execution.batch.as_ref().and_then(|items| items.first())
    {
        render_batch_item(first, &execution.database, execution.no_backslash_escapes)
    } else {
        render(
            &execution.sql_template,
            &execution.parameters,
            &execution.database,
            execution.no_backslash_escapes,
        )
    };
    rendered.warnings.extend(execution.capture_warnings.clone());
    let batch_truncated = execution.batch.as_ref()
        .is_some_and(|items| items.iter().any(|item| item.capture_truncated));
    if batch_truncated {
        rendered.warnings.push("批处理SQL模板已截断".into());
    }
    if execution.capture_truncated
        || batch_truncated
        || execution
            .capture_warnings
            .iter()
            .any(|warning| warning.contains("截断"))
    {
        rendered.status = "truncated".into();
    } else if !rendered.warnings.is_empty() && rendered.status == "complete" {
        rendered.status = "partial".into();
    }
    rendered.warnings.sort();
    rendered.warnings.dedup();
    rendered
}

pub fn render_batch_item(item: &BatchItem, database: &str, no_backslash: Option<bool>) -> Rendered {
    let mut rendered = render(&item.sql_template, &item.parameters, database, no_backslash);
    if item.capture_truncated {
        rendered.status = "truncated".into();
        rendered.warnings.push("批处理SQL模板已截断".into());
    }
    rendered
}

fn value_text(value: &Value) -> Option<String> {
    match value {
        Value::String(s) => Some(s.clone()),
        Value::Number(n) => Some(n.to_string()),
        Value::Bool(b) => Some(b.to_string()),
        _ => None,
    }
}

fn literal(p: &Parameter, database: &str, no_backslash: Option<bool>) -> Option<String> {
    if p.truncated {
        return None;
    }
    let v = value_text(&p.value);
    match p.kind.as_str() {
        "null" => Some("NULL".into()),
        "integer" | "decimal" => {
            let value = v?;
            let valid = value
                .chars()
                .all(|c| c.is_ascii_digit() || "+-.eE".contains(c))
                && value.chars().any(|c| c.is_ascii_digit());
            valid.then_some(value)
        }
        "boolean" => match p.value {
            Value::Bool(true) => Some(if database == "mysql" { "1" } else { "TRUE" }.into()),
            Value::Bool(false) => Some(if database == "mysql" { "0" } else { "FALSE" }.into()),
            _ => None,
        },
        "bytes" => {
            let hex = v?;
            if !hex.chars().all(|c| c.is_ascii_hexdigit()) || hex.len() % 2 != 0 {
                return None;
            }
            Some(if database == "postgresql" {
                format!("decode('{hex}', 'hex')")
            } else {
                format!("X'{hex}'")
            })
        }
        "string" | "date" | "time" | "timestamp" | "uuid" | "json" => {
            let value = v?;
            if p.timezone.is_some() && matches!(p.kind.as_str(), "date" | "time" | "timestamp") {
                return None;
            }
            let escaped = value.replace('\'', "''");
            if database == "postgresql" {
                let quoted = if escaped.contains('\\') || escaped.contains('\0') {
                    if escaped.contains('\0') {
                        return None;
                    }
                    format!("E'{}'", escaped.replace('\\', "\\\\"))
                } else {
                    format!("'{escaped}'")
                };
                return Some(match p.kind.as_str() {
                    "uuid" => format!("{quoted}::uuid"),
                    "json"
                        if p.jdbc_type.as_ref().and_then(value_text).as_deref()
                            == Some("jsonb") =>
                    {
                        format!("{quoted}::jsonb")
                    }
                    "json" => format!("{quoted}::json"),
                    _ => quoted,
                });
            }
            if escaped.contains('\\') || escaped.contains('\0') {
                return match no_backslash {
                    Some(true) if !escaped.contains('\0') => Some(format!("'{escaped}'")),
                    Some(false) => Some(format!(
                        "'{}'",
                        escaped.replace('\\', "\\\\").replace('\0', "\\0")
                    )),
                    _ => None,
                };
            }
            Some(format!("'{escaped}'"))
        }
        _ => None,
    }
}

fn dollar_delimiter(sql: &str) -> Option<&str> {
    if !sql.starts_with('$') {
        return None;
    }
    let end = sql[1..].find('$')? + 1;
    let tag = &sql[1..end];
    if tag.is_empty()
        || (tag
            .chars()
            .next()
            .is_some_and(|c| c.is_ascii_alphabetic() || !c.is_ascii() || c == '_')
            && tag
                .chars()
                .all(|c| c.is_ascii_alphanumeric() || !c.is_ascii() || c == '_'))
    {
        Some(&sql[..=end])
    } else {
        None
    }
}

fn quote_end(sql: &str, quote: u8, escapes: bool) -> Option<usize> {
    let bytes = sql.as_bytes();
    let mut i = 1;
    while i < bytes.len() {
        if escapes && bytes[i] == b'\\' {
            i += 2;
        } else if bytes[i] == quote {
            if bytes.get(i + 1) == Some(&quote) {
                i += 2;
            } else {
                return Some(i + 1);
            }
        } else {
            i += 1;
        }
    }
    None
}

pub fn render(
    template: &str,
    parameters: &[Parameter],
    database: &str,
    no_backslash: Option<bool>,
) -> Rendered {
    let params: BTreeMap<_, _> = parameters.iter().map(|p| (p.index, p)).collect();
    let mut out = String::with_capacity(template.len());
    let mut warnings = Vec::new();
    for parameter in parameters {
        warnings.extend(parameter.capture_warnings.iter()
            .map(|warning| format!("参数{}：{warning}", parameter.index)));
    }
    let mut i = 0;
    let mut index = 1;
    while i < template.len() {
        let tail = &template[i..];
        let b = tail.as_bytes()[0];
        if b == b'\'' || b == b'"' || (b == b'`' && database == "mysql") {
            let e_string = database == "postgresql"
                && b == b'\''
                && i > 0
                && matches!(template.as_bytes()[i - 1], b'e' | b'E');
            let escapes = e_string
                || (b == b'\''
                    && (database == "mysql" && no_backslash != Some(true)
                        || database == "postgresql" && no_backslash == Some(false)));
            match quote_end(tail, b, escapes) {
                Some(end) => {
                    if no_backslash.is_none() && tail[..end].contains('\\') && !e_string {
                        warnings.push("数据库反斜杠规则未知，字符串词法存在歧义".into());
                    }
                    out.push_str(&tail[..end]);
                    i += end;
                }
                None => {
                    out.push_str(tail);
                    warnings.push("字符串或标识符未闭合".into());
                    break;
                }
            }
        } else if tail.starts_with("--")
            && (database != "mysql"
                || tail
                    .as_bytes()
                    .get(2)
                    .is_none_or(|c| c.is_ascii_whitespace()))
            || (b == b'#' && database == "mysql")
        {
            let end = tail.find('\n').map(|e| e + 1).unwrap_or(tail.len());
            out.push_str(&tail[..end]);
            i += end;
        } else if tail.starts_with("/*") {
            let mut depth = 1;
            let mut end = 2;
            if tail.starts_with("/*!") && database == "mysql" {
                warnings.push("MySQL可执行版本注释未验证".into());
            }
            while end < tail.len() && depth > 0 {
                if tail[end..].starts_with("/*") && database == "postgresql" {
                    depth += 1;
                    end += 2;
                } else if tail[end..].starts_with("*/") {
                    depth -= 1;
                    end += 2;
                } else {
                    end += tail[end..].chars().next().unwrap().len_utf8();
                }
            }
            out.push_str(&tail[..end]);
            i += end;
            if depth > 0 {
                warnings.push("块注释未闭合".into());
            }
        } else if database == "postgresql" && b == b'$' && dollar_delimiter(tail).is_some() {
            let delimiter = dollar_delimiter(tail).unwrap();
            if let Some(end) = tail[delimiter.len()..].find(delimiter) {
                let end = end + delimiter.len() * 2;
                out.push_str(&tail[..end]);
                i += end;
            } else {
                out.push_str(tail);
                warnings.push("dollar-quoted字符串未闭合".into());
                break;
            }
        } else if b == b'?' {
            if database == "postgresql" && tail.starts_with("??") {
                out.push('?');
                i += 2;
                continue;
            }
            if let Some(value) = params
                .get(&index)
                .and_then(|p| literal(p, database, no_backslash))
            {
                out.push_str(&value);
            } else {
                out.push_str(&format!("? /* 参数{index}未完整捕获 */"));
                warnings.push(format!("参数{index}缺失、类型未知、时区歧义或已截断"));
            }
            index += 1;
            i += 1;
        } else {
            let c = tail.chars().next().unwrap();
            out.push(c);
            i += c.len_utf8();
        }
    }
    if params.keys().any(|p| *p >= index) || params.len() != parameters.len() {
        warnings.push("参数位置与SQL占位符数量不匹配".into());
    }
    warnings.sort();
    warnings.dedup();
    let truncated = parameters.iter().any(|p| p.truncated);
    Rendered {
        sql: out,
        status: if truncated {
            "truncated"
        } else if warnings.is_empty() {
            "complete"
        } else {
            "partial"
        }
        .into(),
        warnings,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    fn p(index: u32, kind: &str, value: Value) -> Parameter {
        Parameter {
            index,
            kind: kind.into(),
            value,
            ..Default::default()
        }
    }

    #[test]
    fn unverified_object_conversion_keeps_its_reason_and_is_not_interpolated() {
        let parameter: Parameter = serde_json::from_value(json!({
            "index":1, "setter":"setObject", "kind":"unsupported", "value":"1.239",
            "jdbcType":2, "scaleOrLength":2,
            "captureWarnings":["setObject目标类型或精度转换未验证"]
        })).unwrap();
        let rendered = render("SELECT ?", &[parameter], "postgresql", Some(true));
        assert_eq!(rendered.status, "partial");
        assert!(!rendered.sql.contains("1.239"));
        assert!(rendered.warnings.iter().any(|warning| warning.contains("setObject")));
    }

    #[test]
    fn a_truncated_batch_item_cannot_be_advertised_as_complete() {
        let execution: Execution = serde_json::from_value(json!({
            "sessionId":"s", "seq":"1", "executionId":"s:1", "statementId":"1",
            "database":"mysql", "operation":"batch", "startedAt":"2026-12-04T00:00:00Z",
            "durationNanos":"1", "threadId":"1", "sqlTemplate":"", "outcome":"success",
            "batch":[{"sqlTemplate":"SELECT 1", "parameters":[], "captureTruncated":true}]
        })).unwrap();
        assert_eq!(render_execution(&execution).status, "truncated");
    }

    #[test]
    fn exact_decimal_and_quote() {
        let r = render(
            "SELECT ? AS n, ? AS name",
            &[
                p(1, "decimal", json!("9007199254740993.123")),
                p(2, "string", json!("O'Brien 中文")),
            ],
            "mysql",
            Some(false),
        );
        assert_eq!(
            r.sql,
            "SELECT 9007199254740993.123 AS n, 'O''Brien 中文' AS name"
        );
        assert_eq!(r.status, "complete");
    }

    #[test]
    fn quotes_comments_and_identifiers_do_not_consume_parameters() {
        let r = render(
            "SELECT '?', \"?\", `?` FROM t /* ? */ WHERE id=? -- ?\n# ?\n",
            &[p(1, "integer", json!("7"))],
            "mysql",
            Some(false),
        );
        assert!(r.sql.contains("id=7"));
        assert_eq!(r.status, "complete");
    }

    #[test]
    fn postgres_json_operators_and_dollar_quotes() {
        let r = render(
            "SELECT $$?$$, $tag$?$tag$, data ?? ?, data ??| ? FROM t WHERE id=?",
            &[
                p(1, "string", json!("name")),
                p(2, "string", json!("keys")),
                p(3, "integer", json!("8")),
            ],
            "postgresql",
            None,
        );
        assert_eq!(
            r.sql,
            "SELECT $$?$$, $tag$?$tag$, data ? 'name', data ?| 'keys' FROM t WHERE id=8"
        );
        assert_eq!(r.status, "complete");
    }

    #[test]
    fn nested_comments_and_unicode_are_preserved() {
        let r = render(
            "SELECT /* 中文 /* ? */ ? */ ?",
            &[p(1, "integer", json!("1"))],
            "postgresql",
            None,
        );
        assert_eq!(r.sql, "SELECT /* 中文 /* ? */ ? */ 1");
    }

    #[test]
    fn unicode_dollar_tags_do_not_consume_parameters() {
        let r = render(
            "SELECT $中文😀$FROM ?$中文😀$, ?",
            &[p(1, "integer", json!("7"))],
            "postgresql",
            Some(true),
        );
        assert_eq!(r.sql, "SELECT $中文😀$FROM ?$中文😀$, 7");
        assert_eq!(r.status, "complete");
    }

    #[test]
    fn unknown_backslash_mode_is_partial() {
        assert_eq!(
            render("SELECT ?", &[p(1, "string", json!(r"a\b"))], "mysql", None).status,
            "partial"
        );
        assert_eq!(
            render(
                "SELECT ?",
                &[p(1, "string", json!(r"a\b"))],
                "mysql",
                Some(false)
            )
            .sql,
            r"SELECT 'a\\b'"
        );
        assert_eq!(
            render(
                "SELECT ?",
                &[p(1, "string", json!(r"a\b"))],
                "mysql",
                Some(true)
            )
            .sql,
            r"SELECT 'a\b'"
        );
    }

    #[test]
    fn postgres_escape_string_and_binary() {
        let r = render(
            "SELECT E'a\\\\?b', ?, ?",
            &[p(1, "string", json!(r"a\b")), p(2, "bytes", json!("00ff"))],
            "postgresql",
            None,
        );
        assert_eq!(r.status, "complete");
        assert!(r.sql.contains("decode('00ff', 'hex')"));
    }

    #[test]
    fn missing_unknown_and_truncated_are_explicit() {
        assert_eq!(render("SELECT ?", &[], "mysql", None).status, "partial");
        assert_eq!(
            render("SELECT ?", &[p(1, "stream", Value::Null)], "mysql", None).status,
            "partial"
        );
        let mut param = p(1, "string", json!("limited"));
        param.truncated = true;
        assert_eq!(
            render("SELECT ?", &[param], "mysql", None).status,
            "truncated"
        );
    }

    #[test]
    fn invalid_numeric_values_cannot_change_sql() {
        let r = render(
            "SELECT ?",
            &[p(1, "integer", json!("1; DROP TABLE t"))],
            "mysql",
            None,
        );
        assert_eq!(r.status, "partial");
        assert!(!r.sql.contains("DROP"));
    }

    #[test]
    fn empty_template_and_unterminated_strings() {
        assert_eq!(render("", &[], "mysql", None).status, "complete");
        assert_eq!(render("SELECT '?", &[], "mysql", None).status, "partial");
    }
}
