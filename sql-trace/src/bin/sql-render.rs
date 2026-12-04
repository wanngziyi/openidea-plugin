use openidea_sql_trace::{protocol::Execution, sql::render_execution};
use std::io::{self, BufRead};

fn main() {
    for line in io::stdin().lock().lines() {
        let Ok(line) = line else { break };
        match serde_json::from_str::<Execution>(&line) {
            Ok(execution) => println!(
                "{}",
                serde_json::to_string(&render_execution(&execution)).unwrap()
            ),
            Err(_) => println!(r#"{{"error":"invalid-execution"}}"#),
        }
    }
}
