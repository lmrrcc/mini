#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
MINI_SLACK_TEST_SECRET=${MINI_SLACK_TEST_SECRET:-$(openssl rand -hex 32)}
export MINI_SLACK_TEST_SECRET
mini_slack_project="mini-slack-$(date +%s)-$$"
cleanup() {
  docker compose -p "$mini_slack_project" -f docker-compose.test.yml --profile consumer down -v
}
trap cleanup EXIT
trap 'exit 130' INT TERM
docker compose -p "$mini_slack_project" -f docker-compose.test.yml --profile consumer build
docker compose -p "$mini_slack_project" -f docker-compose.test.yml up -d --wait mini-slack
docker compose -p "$mini_slack_project" -f docker-compose.test.yml --profile consumer run --rm consumer
