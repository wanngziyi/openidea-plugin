#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
mvn -B -ntp -f sql-agent/pom.xml verify
npm ci --ignore-scripts
npm run typecheck
npm test
npm run build
cargo test --locked --lib
cargo build --locked --release --target wasm32-wasip2 --lib
mkdir -p agent dist
cp sql-agent/target/sql-agent.jar agent/sql-agent.jar
cp target/wasm32-wasip2/release/openidea_sql_trace.wasm dist/plugin.wasm
node scripts/test-wire.mjs
python3 scripts/package.py
