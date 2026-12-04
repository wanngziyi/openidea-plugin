pub mod protocol;
pub mod sql;

use openidea_plugin::views::{View, ViewEvent, Viewport, Views};
use openidea_plugin::{
    Context, Error, Event, EventKind, FileKind, Invocation, Plugin, host, register_plugin,
};
use protocol::{Execution, SessionDescriptor};
use serde_json::{Value, json};
use std::collections::{BTreeMap, BTreeSet, VecDeque};

const VIEW: &str = "sql-trace";
const REGISTRY: &str = "~/.openidea-sql-trace/sessions";
const MAX_RECORDS: usize = 2000;
const MAX_BYTES: usize = 16 * 1024 * 1024;
const WS_DRAIN_LIMIT: u32 = 32;

struct Connection {
    socket: host::WebSocket,
    project: String,
    verified: bool,
    reported_loss: u64,
}

struct Record {
    execution: Execution,
    bytes: usize,
    project: String,
}

#[derive(Default)]
pub struct SqlTrace {
    descriptors: BTreeMap<String, SessionDescriptor>,
    connections: BTreeMap<String, Connection>,
    statuses: BTreeMap<String, String>,
    records: VecDeque<Record>,
    seen: BTreeSet<(String, String)>,
    bytes: usize,
    evicted: u64,
    lost: u64,
    watched: BTreeSet<String>,
    clients: BTreeMap<String, String>,
    reply_to: Option<String>,
    last_sequence: BTreeMap<String, u64>,
}

fn project_root(ctx: &Invocation) -> Result<String, Error> {
    ctx.project()
        .ok_or_else(|| Error::Failed("请先打开项目".into()))?
        .root()
}

fn registry_missing(error: &Error, registry: &str) -> bool {
    // 宿主先规范化外部路径，目录尚未创建时返回 Invalid，而不是 SDK mock 的 NotFound。
    matches!(error, Error::NotFound(_))
        || matches!(error, Error::Invalid(message) if message == &format!("{registry}: no such file"))
}

impl SqlTrace {
    fn post(&self, mut value: Value) -> Result<(), Error> {
        if let Some(client) = &self.reply_to {
            value["clientId"] = json!(client);
        } else {
            return Ok(());
        }
        host::post_view_message(VIEW, &value.to_string())
    }

    fn post_project(&self, value: Value, root: &str) -> Result<(), Error> {
        for (client, project) in &self.clients {
            if project != root {
                continue;
            }
            let mut message = value.clone();
            message["clientId"] = json!(client);
            host::post_view_message(VIEW, &message.to_string())?;
        }
        Ok(())
    }

    fn discover(&mut self, root: &str) -> Result<(), Error> {
        self.discover_at(root, REGISTRY)
    }

    fn discover_at(&mut self, root: &str, registry: &str) -> Result<(), Error> {
        let roots = host::projects()?
            .iter()
            .filter_map(|p| p.root().ok())
            .collect::<Vec<_>>();
        let entries = match host::fs::read_dir(registry) {
            Ok(entries) => Some(entries),
            Err(e) if registry_missing(&e, registry) => {
                self.watched.remove(root);
                None
            }
            Err(e) => return Err(e),
        };
        if entries.is_some() && !self.watched.contains(root) {
            match host::watch_paths(&[registry]) {
                Ok(()) => { self.watched.insert(root.into()); }
                Err(e) if registry_missing(&e, registry) => {}
                Err(e) => return Err(e),
            }
        }
        let mut found = BTreeMap::new();
        for entry in entries.into_iter().flatten() {
            if entry.kind != FileKind::File || !entry.name.ends_with(".json") {
                continue;
            }
            let path = format!("{registry}/{}", entry.name);
            let Ok(stat) = host::fs::stat(&path) else {
                continue;
            };
            if stat.size > 8192 || stat.kind != FileKind::File {
                continue;
            }
            let Ok(text) = host::fs::read_file(&path) else {
                continue;
            };
            let Ok(descriptor) = serde_json::from_str::<SessionDescriptor>(&text) else {
                continue;
            };
            if descriptor.valid() && descriptor.belongs_to(root, &roots) {
                found.insert(descriptor.session_id.clone(), descriptor);
            }
        }
        self.descriptors.retain(|id, d| {
            !d.belongs_to(root, &roots)
                || found.contains_key(id)
                || self.connections.contains_key(id)
        });
        self.descriptors.extend(found);
        self.state(root)
    }

    fn connect(&mut self, id: &str, ctx: &Invocation) -> Result<(), Error> {
        let root = project_root(ctx)?;
        let d = self
            .descriptors
            .get(id)
            .ok_or_else(|| Error::Failed("会话不存在，请刷新".into()))?;
        let roots = host::projects()?
            .iter()
            .filter_map(|p| p.root().ok())
            .collect::<Vec<_>>();
        if !d.belongs_to(&root, &roots) {
            return Err(Error::Denied("会话不属于当前项目".into()));
        }
        if self.connections.contains_key(id) {
            return self.state(&root);
        }
        if self.connections.len() >= 8 {
            return Err(Error::Failed(
                "最多同时连接8个会话，请先断开其他会话".into(),
            ));
        }
        let project = ctx
            .project()
            .ok_or_else(|| Error::Failed("项目已关闭".into()))?;
        let socket = host::WebSocket::connect(
            &project,
            &host::WebSocketRequest {
                url: format!("ws://127.0.0.1:{}/sql-trace", d.port),
                headers: vec![("Authorization".into(), format!("Bearer {}", d.auth_token))],
                subprotocol: "openidea-sql-trace.v1".into(),
            },
        )?;
        self.connections.insert(
            id.into(),
            Connection {
                socket,
                project: root.clone(),
                verified: false,
                reported_loss: 0,
            },
        );
        self.statuses.insert(id.into(), "connecting".into());
        self.state(&root)
    }

    fn state(&self, root: &str) -> Result<(), Error> {
        let roots = host::projects()?
            .iter()
            .filter_map(|p| p.root().ok())
            .collect::<Vec<_>>();
        let sessions = self.descriptors.values().filter(|d| d.belongs_to(root, &roots)).map(|d| {
            json!({
                "id": d.session_id, "pid": d.pid, "startedAt": d.started_at,
                "directory": d.working_directory, "agentVersion": d.agent_version,
                "status": self.statuses.get(&d.session_id).map(String::as_str).unwrap_or("available")
            })
        }).collect::<Vec<_>>();
        self.post_project(
            json!({
                "type":"state", "sessions":sessions, "lost":self.lost, "evicted":self.evicted,
                "count":self.records.iter().filter(|r| r.project == root).count(),
                "cachePolicy":"仅内存历史；插件重载后重新建立缓存"
            }),
            root,
        )
    }

    fn page(&self, root: &str, request: &Value) -> Result<(), Error> {
        let query = request["query"].as_str().unwrap_or("").to_lowercase();
        let session = request["sessionId"].as_str().unwrap_or("");
        let outcome = request["outcome"].as_str().unwrap_or("");
        let database = request["database"].as_str().unwrap_or("");
        let offset = request["offset"]
            .as_u64()
            .unwrap_or(0)
            .min(MAX_RECORDS as u64) as usize;
        let rows = self
            .records
            .iter()
            .filter(|r| {
                let e = &r.execution;
                r.project == root
                    && (session.is_empty() || e.session_id == session)
                    && (outcome.is_empty() || e.outcome == outcome)
                    && (database.is_empty() || e.database == database)
                    && (query.is_empty()
                        || e.sql_template.to_lowercase().contains(&query)
                        || sql::render(
                            &e.sql_template,
                            &e.parameters,
                            &e.database,
                            e.no_backslash_escapes,
                        )
                        .sql
                        .to_lowercase()
                        .contains(&query))
            })
            .collect::<Vec<_>>();
        let summaries = rows.iter().skip(offset).take(100).map(|r| {
            let e = &r.execution;
            json!({
                "id": e.execution_id, "sessionId": e.session_id, "startedAt":e.started_at,
                "durationNanos":e.duration_nanos, "database":e.database, "outcome":e.outcome,
                "operation":e.operation, "preview":e.sql_template.chars().take(100).collect::<String>(),
                "warning":!e.capture_warnings.is_empty()
                    || e.parameters.iter().any(|parameter| !parameter.capture_warnings.is_empty())
            })
        }).collect::<Vec<_>>();
        self.post(
            json!({"type":"page","offset":offset,"total":rows.len(),"rows":summaries,"requestId":request["requestId"]}),
        )
    }

    fn detail(&self, root: &str, id: &str, include_batch: bool) -> Result<(), Error> {
        let record = self
            .records
            .iter()
            .find(|r| r.project == root && r.execution.execution_id == id)
            .ok_or_else(|| Error::Failed("记录已淘汰或不属于当前项目".into()))?;
        let e = &record.execution;
        let rendered = sql::render_execution(e);
        let batch = e.batch.as_ref().filter(|_| include_batch).map(|items| items.iter().map(|item| {
            json!({
                "sqlTemplate":item.sql_template, "parameters":item.parameters, "result":item.result,
                "rendered":sql::render_batch_item(item,&e.database,e.no_backslash_escapes)
            })
        }).collect::<Vec<_>>());
        // 先序列化整条Execution再删除batch仍会复制全部批次，不能实现按需传输。
        let execution = json!({
            "sessionId":e.session_id, "seq":e.seq, "executionId":e.execution_id,
            "statementId":e.statement_id, "database":e.database, "operation":e.operation,
            "startedAt":e.started_at, "durationNanos":e.duration_nanos, "threadId":e.thread_id,
            "sqlTemplate":e.sql_template, "parameters":e.parameters, "outcome":e.outcome,
            "affectedRows":e.affected_rows, "error":e.error, "captureWarnings":e.capture_warnings,
            "noBackslashEscapes":e.no_backslash_escapes, "captureTruncated":e.capture_truncated,
            "source":e.source
        });
        self.post(json!({"type":"detail","execution":execution,"rendered":rendered,"batch":batch,
            "batchCount":e.batch.as_ref().map_or(0, Vec::len)}))
    }

    fn accept_execution(&mut self, execution: Execution, root: &str, bytes: usize) -> bool {
        let Ok(sequence) = execution.seq.parse::<u64>() else {
            self.lost += 1;
            return false;
        };
        if self
            .last_sequence
            .get(&execution.session_id)
            .is_some_and(|last| sequence <= *last)
        {
            return false;
        }
        self.last_sequence
            .insert(execution.session_id.clone(), sequence);
        let key = (execution.session_id.clone(), execution.seq.clone());
        if !self.seen.insert(key) {
            return false;
        }
        self.bytes += bytes;
        self.records.push_back(Record {
            execution,
            project: root.into(),
            bytes,
        });
        while self.records.len() > MAX_RECORDS || self.bytes > MAX_BYTES {
            if let Some(old) = self.records.pop_front() {
                self.bytes -= old.bytes;
                self.seen
                    .remove(&(old.execution.session_id, old.execution.seq));
                self.evicted += 1;
            }
        }
        true
    }

    fn drain(&mut self, connection_id: u64) -> Result<(), Error> {
        let Some(id) = self
            .connections
            .iter()
            .find(|(_, c)| c.socket.id() == connection_id)
            .map(|(id, _)| id.clone())
        else {
            return Ok(());
        };
        let (batch, root) = {
            let c = &self.connections[&id];
            (c.socket.drain(WS_DRAIN_LIMIT)?, c.project.clone())
        };
        let lost_before = self.lost;
        let mut records_changed = false;
        let mut state_changed = false;
        for bytes in batch.messages {
            if bytes.len() > 256 * 1024 {
                self.lost += 1;
                continue;
            }
            let value: Value = match serde_json::from_slice(&bytes) {
                Ok(v) => v,
                Err(_) => {
                    self.lost += 1;
                    continue;
                }
            };
            if value["sessionId"].as_str() != Some(&id)
                || value["protocolVersion"].as_u64() != Some(1)
            {
                self.disconnect(&id);
                return Err(Error::Failed("会话协议或身份不匹配".into()));
            }
            match value["type"].as_str() {
                Some("hello") => {
                    state_changed = true;
                    if let Some(c) = self.connections.get_mut(&id) {
                        c.verified = true;
                        c.socket.send(
                            json!({"type":"subscribe","protocolVersion":1,"afterSeq":self.last_sequence.get(&id).map(u64::to_string)})
                                .to_string().as_bytes()
                        )?;
                        self.statuses.insert(id.clone(), "subscribing".into());
                    }
                }
                Some("subscribed") => {
                    state_changed = true;
                    self.statuses.insert(id.clone(), "connected".into());
                }
                Some("sql-execution") if self.connections.get(&id).is_some_and(|c| c.verified) => {
                    match serde_json::from_value::<Execution>(value) {
                        Ok(e) => records_changed |= self.accept_execution(e, &root, bytes.len()),
                        Err(_) => self.lost += 1,
                    }
                }
                Some("gap") => {
                    if let Some(c) = self.connections.get_mut(&id) {
                        let reported = value["droppedTotal"].as_u64().unwrap_or(c.reported_loss);
                        self.lost += reported.saturating_sub(c.reported_loss);
                        c.reported_loss = reported;
                    }
                    if value["reason"].as_str() == Some("capture-paused") {
                        self.post_project(
                            json!({"type":"error","message":"重新连接：采集暂停期间的SQL/参数未保留，存在数量未知的历史缺口。"}),
                            &root,
                        )?;
                    }
                }
                Some("session-ending") => {
                    state_changed = true;
                    self.statuses.insert(id.clone(), "ended".into());
                }
                _ => {}
            }
        }
        if batch.closed {
            state_changed = true;
            self.connections.remove(&id);
            if self.statuses.get(&id).map(String::as_str) != Some("ended") {
                self.statuses.insert(id, "disconnected".into());
            }
        }
        if records_changed || state_changed || self.lost != lost_before {
            self.state(&root)?;
        }
        if records_changed {
            self.post_project(json!({"type":"records-changed"}), &root)?;
        }
        Ok(())
    }

    fn disconnect(&mut self, id: &str) {
        if let Some(c) = self.connections.remove(id) {
            let _ = c.socket.close();
        }
        self.statuses.insert(id.into(), "disconnected".into());
    }

    fn handle_message(&mut self, request: Value, ctx: &Invocation) -> Result<(), Error> {
        let root = project_root(ctx)?;
        let client = request["clientId"]
            .as_str()
            .filter(|id| id.len() == 32 && id.chars().all(|c| c.is_ascii_hexdigit()))
            .ok_or_else(|| Error::Invalid("面板客户端标识无效".into()))?;
        self.clients.insert(client.into(), root.clone());
        self.reply_to = Some(client.into());
        let id = request["sessionId"].as_str().unwrap_or("");
        match request["op"].as_str() {
            Some("ready" | "refresh-sessions") => self.discover(&root),
            Some("connect-session") if request["confirmed"].as_bool() == Some(true) => {
                self.connect(id, ctx)
            }
            Some("disconnect-session") => {
                if self.connections.get(id).is_some_and(|c| c.project == root) {
                    self.disconnect(id);
                }
                self.state(&root)
            }
            Some("request-page") => self.page(&root, &request),
            Some("request-detail") => self.detail(&root, request["id"].as_str().unwrap_or(""),
                request["includeBatch"].as_bool().unwrap_or(true)),
            Some("clear-session") => {
                self.records.retain(|r| {
                    let keep =
                        r.project != root || (!id.is_empty() && r.execution.session_id != id);
                    if !keep {
                        self.bytes -= r.bytes;
                        self.seen
                            .remove(&(r.execution.session_id.clone(), r.execution.seq.clone()));
                    }
                    keep
                });
                self.state(&root)?;
                self.post_project(json!({"type":"records-changed"}), &root)
            }
            Some("copy") => {
                let record = self
                    .records
                    .iter()
                    .find(|r| {
                        r.project == root
                            && r.execution.execution_id == request["id"].as_str().unwrap_or("")
                    })
                    .ok_or_else(|| Error::Failed("记录已不存在".into()))?;
                let e = &record.execution;
                let text = match request["content"].as_str() {
                    Some("template") => e.sql_template.clone(),
                    Some("parameters") => {
                        serde_json::to_string_pretty(&e.parameters).unwrap_or_default()
                    }
                    _ => sql::render_execution(e).sql,
                };
                host::copy_to_clipboard(&text)?;
                self.post(json!({"type":"copied"}))
            }
            _ => Err(Error::Invalid("未知或未经确认的面板操作".into())),
        }
    }
}

impl Plugin for SqlTrace {
    fn activate(&mut self, _ctx: &Context) -> Result<(), Error> {
        host::subscribe(EventKind::WebsocketReady)?;
        host::subscribe(EventKind::ProjectClosed)?;
        Ok(())
    }

    fn run_command(
        &mut self,
        id: &str,
        _ctx: &Invocation,
        _arg: Option<&str>,
    ) -> Result<Option<String>, Error> {
        if id != "open" {
            return Err(Error::NotFound(id.into()));
        }
        host::reveal_view(VIEW)?;
        Ok(None)
    }

    fn handle_events(&mut self, events: &[Event], ctx: &Invocation) {
        self.reply_to = None;
        for event in events {
            let error_project = match event {
                Event::WebSocketReady(ready) => self
                    .connections
                    .values()
                    .find(|connection| connection.socket.id() == ready.connection)
                    .map(|connection| connection.project.clone()),
                _ => project_root(ctx).ok(),
            };
            let result = match event {
                Event::WebSocketReady(ready) => self.drain(ready.connection),
                Event::WatchedFilesChanged(changes) => changes
                    .project
                    .clone()
                    .map(Ok)
                    .unwrap_or_else(|| project_root(ctx))
                    .and_then(|root| self.discover(&root)),
                Event::ProjectClosed(root) => {
                    let ids = self
                        .connections
                        .iter()
                        .filter(|(_, c)| &c.project == root)
                        .map(|(id, _)| id.clone())
                        .collect::<Vec<_>>();
                    for id in ids {
                        self.disconnect(&id);
                    }
                    self.watched.remove(root);
                    self.clients.retain(|_, project| project != root);
                    Ok(())
                }
                _ => Ok(()),
            };
            if let Err(e) = result
                && let Some(root) = error_project
            {
                let _ = self.post_project(json!({"type":"error","message":e.to_string()}), &root);
            }
        }
    }
}

impl Views for SqlTrace {
    fn render(
        &mut self,
        _view: &str,
        _viewport: Option<Viewport>,
        _ctx: &Invocation,
    ) -> Result<View, Error> {
        Ok(View::message("SQL Trace Web面板"))
    }

    fn handle(&mut self, _view: &str, event: ViewEvent, ctx: &Invocation) -> Result<(), Error> {
        if let ViewEvent::Message(message) = event {
            let request = serde_json::from_str::<Value>(&message)
                .map_err(|_| Error::Invalid("无效的面板消息".into()))?;
            if let Err(e) = self.handle_message(request, ctx) {
                self.post(json!({"type":"error","message":e.to_string()}))?;
            }
            self.reply_to = None;
        }
        Ok(())
    }
}

register_plugin!(SqlTrace, views);

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn host_missing_registry_invalid_is_empty_but_other_errors_are_not() {
        assert!(registry_missing(&Error::NotFound(REGISTRY.into()), REGISTRY));
        assert!(registry_missing(&Error::Invalid(format!("{REGISTRY}: no such file")), REGISTRY));
        for error in [
            Error::Denied(format!("fs.read:{REGISTRY}")),
            Error::Invalid(format!("{REGISTRY}: not a directory")),
            Error::Invalid("/other: no such file".into()),
            Error::Failed(format!("{REGISTRY}: permission denied")),
        ] {
            assert!(!registry_missing(&error, REGISTRY));
        }
    }

    #[test]
    fn missing_registry_removes_stale_sessions_but_keeps_active_connections() {
        let mock = openidea_plugin::mock::MockHost::install()
            .with_capabilities(&["project.read", "events", "net:127.0.0.1",
                "fs.read:/registry"]);
        let mut app = SqlTrace::default();
        let stale: SessionDescriptor = serde_json::from_value(json!({
            "protocolVersion":1, "agentVersion":"0.1.0", "sessionId":"stale",
            "pid":"1", "startedAt":"2026-12-04T08:00:00Z",
            "workingDirectory":"/project", "port":1234, "authToken":"a".repeat(64)
        })).unwrap();
        let mut active = stale.clone();
        active.session_id = "active".into();
        app.descriptors.insert("stale".into(), stale);
        app.descriptors.insert("active".into(), active);
        app.watched.insert("/project".into());
        let socket = host::WebSocket::connect(
            &mock.invocation().project().unwrap(),
            &host::WebSocketRequest {
                url: "wss://127.0.0.1:1234/sql-trace".into(),
                headers: vec![], subprotocol: "openidea-sql-trace.v1".into(),
            },
        ).unwrap();
        app.connections.insert("active".into(), Connection {
            socket, project:"/project".into(), verified:true, reported_loss:0,
        });
        app.discover_at("/project", "/registry").unwrap();
        assert!(!app.descriptors.contains_key("stale"));
        assert!(app.descriptors.contains_key("active"));
        assert!(app.connections.contains_key("active"));
        assert!(!app.watched.contains("/project"));
    }

    #[test]
    fn first_agent_session_is_discovered_after_an_initially_missing_directory() {
        let mock = openidea_plugin::mock::MockHost::install()
            .with_capabilities(&["project.read", "events", "fs.read:/registry"]);
        let mut app = SqlTrace::default();
        app.clients.insert("client".into(), "/project".into());
        // 固定 SDK mock 不展开 ~/，文件流程用绝对路径；真实缺失错误另测。
        app.discover_at("/project", "/registry").unwrap();
        assert!(app.descriptors.is_empty());
        assert!(mock.watched_paths().is_empty());
        mock.add_external_file("/registry/session.json", &json!({
            "protocolVersion":1, "agentVersion":"0.1.0", "sessionId":"session",
            "pid":"1", "startedAt":"2026-12-04T08:00:00Z",
            "workingDirectory":"/project", "port":1234, "authToken":"a".repeat(64)
        }).to_string());
        app.discover_at("/project", "/registry").unwrap();
        assert!(app.descriptors.contains_key("session"));
        assert_eq!(mock.watched_paths(), vec!["/registry".to_string()]);
        let response: Value = serde_json::from_str(&mock.view_messages().last().unwrap().1).unwrap();
        assert_eq!(response["sessions"][0]["id"], "session");
        assert!(response["sessions"][0].get("authToken").is_none());
    }

    #[test]
    fn project_close_is_subscribed_and_local_watch_state_is_released() {
        let mock = openidea_plugin::mock::MockHost::install().with_capabilities(&["events"]);
        let mut app = SqlTrace::default();
        app.activate(&mock.context("aohan.sql-trace")).unwrap();
        assert!(mock.subscriptions().contains(&EventKind::ProjectClosed));
        app.watched.insert("/project".into());
        app.clients.insert("client".into(), "/project".into());
        app.handle_events(&[Event::ProjectClosed("/project".into())], &mock.invocation());
        assert!(!app.watched.contains("/project"));
        assert!(app.clients.is_empty());
    }

    #[test]
    fn heartbeat_without_changes_does_not_refresh_the_panel() {
        let mock = openidea_plugin::mock::MockHost::install()
            .with_capabilities(&["project.read", "net:127.0.0.1"]);
        let socket = host::WebSocket::connect(
            &mock.invocation().project().unwrap(),
            &host::WebSocketRequest {
                url: "wss://127.0.0.1:1234/sql-trace".into(),
                headers: vec![],
                subprotocol: "openidea-sql-trace.v1".into(),
            },
        ).unwrap();
        let connection = socket.id();
        let mut app = SqlTrace::default();
        app.clients.insert("client".into(), "/project".into());
        app.connections.insert("session".into(), Connection {
            socket, project: "/project".into(), verified: true, reported_loss: 0,
        });
        mock.push_websocket_message(connection,
            br#"{"type":"heartbeat","sessionId":"session","protocolVersion":1}"#).unwrap();
        app.drain(connection).unwrap();
        assert!(mock.view_messages().is_empty());
        let mut execution = execution(1);
        execution.session_id = "session".into();
        execution.execution_id = "session:1".into();
        app.accept_execution(execution.clone(), "/project", 100);
        let mut repeated = serde_json::to_value(execution).unwrap();
        repeated["type"] = json!("sql-execution");
        repeated["protocolVersion"] = json!(1);
        mock.push_websocket_message(connection, repeated.to_string().as_bytes()).unwrap();
        app.drain(connection).unwrap();
        assert!(mock.view_messages().is_empty());
        mock.push_websocket_message(connection, b"invalid JSON").unwrap();
        app.drain(connection).unwrap();
        assert_eq!(app.lost, 1);
        assert!(mock.view_messages().iter().all(|(_, message)| {
            serde_json::from_str::<Value>(message).unwrap()["type"] == "state"
        }));
    }

    #[test]
    fn batch_details_are_rendered_only_when_requested() {
        let mock = openidea_plugin::mock::MockHost::install().with_capabilities(&["project.read"]);
        let mut app = SqlTrace::default();
        let mut e = execution(1);
        e.batch = Some(serde_json::from_value(json!([
            {"sqlTemplate":"SELECT 1", "parameters":[], "result":"1", "captureTruncated":true}
        ])).unwrap());
        app.accept_execution(e, "/project", 100);
        let request = json!({"op":"request-detail", "clientId":"a".repeat(32),
            "id":"s:1", "includeBatch":false});
        app.handle_message(request.clone(), &mock.invocation()).unwrap();
        let response: Value = serde_json::from_str(&mock.view_messages().last().unwrap().1).unwrap();
        assert_eq!(response["batchCount"], 1);
        assert!(response["batch"].is_null());
        assert!(response["execution"].get("batch").is_none());
        let mut request = request;
        request["includeBatch"] = json!(true);
        app.handle_message(request.clone(), &mock.invocation()).unwrap();
        let response: Value = serde_json::from_str(&mock.view_messages().last().unwrap().1).unwrap();
        assert_eq!(response["batch"][0]["rendered"]["sql"], "SELECT 1");
        assert_eq!(response["batch"][0]["rendered"]["status"], "truncated");
        request.as_object_mut().unwrap().remove("includeBatch");
        app.handle_message(request, &mock.invocation()).unwrap();
        let response: Value = serde_json::from_str(&mock.view_messages().last().unwrap().1).unwrap();
        assert_eq!(response["batch"].as_array().unwrap().len(), 1);
    }

    #[test]
    fn websocket_drain_limit_matches_host_contract() {
        // SDK mock允许256帧，实际宿主上限是32，不能只靠mock推断。
        assert!((1..=32).contains(&WS_DRAIN_LIMIT));
    }

    #[test]
    fn global_websocket_errors_are_reported_to_the_bound_project() {
        let mock = openidea_plugin::mock::MockHost::install()
            .with_capabilities(&["project.read", "net:127.0.0.1"]);
        let project = mock.invocation().project().unwrap();
        let socket = host::WebSocket::connect(
            &project,
            &host::WebSocketRequest {
                url: "wss://127.0.0.1:1234/sql-trace".into(),
                headers: vec![],
                subprotocol: "openidea-sql-trace.v1".into(),
            },
        )
        .unwrap();
        let connection = socket.id();
        let mut app = SqlTrace::default();
        app.clients.insert("client".into(), "/project".into());
        app.connections.insert(
            "session".into(),
            Connection {
                socket,
                project: "/project".into(),
                verified: false,
                reported_loss: 0,
            },
        );
        mock.push_websocket_message(connection, br#"{"sessionId":"wrong","protocolVersion":1}"#)
            .unwrap();
        mock.set_project_root(None);
        app.handle_events(
            &[Event::WebSocketReady(openidea_plugin::WebSocketReady {
                plugin_id: "aohan.sql-trace".into(),
                connection,
            })],
            &mock.invocation(),
        );
        assert!(mock.view_messages().iter().any(|(_, message)| {
            let value: Value = serde_json::from_str(message).unwrap();
            value["type"] == "error" && value["clientId"] == "client"
        }));
    }

    fn execution(seq: usize) -> Execution {
        serde_json::from_value(json!({
            "sessionId":"s", "seq":seq.to_string(), "executionId":format!("s:{seq}"), "statementId":"1",
            "database":"mysql", "operation":"query", "startedAt":"2026-12-03T10:00:00Z",
            "durationNanos":"1", "threadId":"1", "sqlTemplate":"SELECT 1", "outcome":"success"
        })).unwrap()
    }

    #[test]
    fn records_are_deduplicated_and_bounded() {
        let mut app = SqlTrace::default();
        app.accept_execution(execution(0), "/p", 10);
        app.accept_execution(execution(0), "/p", 10);
        assert_eq!(app.records.len(), 1);
        for i in 1..=MAX_RECORDS {
            app.accept_execution(execution(i), "/p", 10);
        }
        assert_eq!(app.records.len(), MAX_RECORDS);
        assert_eq!(app.evicted, 1);
        assert_eq!(app.bytes, MAX_RECORDS * 10);
        app.accept_execution(execution(0), "/p", 10);
        assert_eq!(app.records.len(), MAX_RECORDS);
    }

    #[test]
    fn byte_budget_is_enforced() {
        let mut app = SqlTrace::default();
        app.accept_execution(execution(1), "/p", MAX_BYTES);
        app.accept_execution(execution(2), "/p", 1);
        assert_eq!(app.records.len(), 1);
        assert_eq!(app.bytes, 1);
    }
}
