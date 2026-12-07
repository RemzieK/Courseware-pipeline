#!/usr/bin/env bash
# Създава задачите за Седмица 3 в GitHub, задава ги на отговорниците и ги добавя в борда.
#
# Изисква: GitHub CLI (gh), влязъл с gh auth login и gh auth refresh -s project
#
# Употреба (в Git Bash, от папката на проекта):
#   ./scripts/create_issues_week3.sh
#
# Пусни го само веднъж – повторно пускане създава дублирани задачи.
set -euo pipefail

REPO="RemzieK/Courseware-pipeline"
PROJECT="1"
PROJECT_OWNER="RadostinPavlov"
DIR="$(cd "$(dirname "$0")" && pwd)"
TSV="$DIR/issues_week3.tsv"

if gh issue list --repo "$REPO" --search "UC-79 in:title" --state all --json number --jq length | grep -qv '^0$'; then
  echo "Задачите за Седмица 3 вече съществуват (има UC-79). Спирам, за да няма дубликати."
  exit 1
fi

label() { gh label create "$1" --repo "$REPO" --color "$2" --description "$3" --force >/dev/null; }

echo "Етикети..."
label week:3 0E8A16 "Седмица 3"
label w3:1-deploy-iac BFDADC "Седм. 3, изискване 1 – обновяване без престой и IaC"
label w3:2-resilience-dr BFDADC "Седм. 3, изискване 2 – изолация и бедствия"
label w3:3-observability-zero-trust BFDADC "Седм. 3, изискване 3 – наблюдение и нулево доверие"
label w3:4-finops BFDADC "Седм. 3, изискване 4 – FinOps"
# P0/P1, role:*, req:general и day:1..5 вече съществуват от Седмица 1.

echo "Задачи..."
while IFS=$'\t' read -r title body labels assignee; do
  url=$(gh issue create --repo "$REPO" --title "$title" --body "$(printf '%b' "$body")" --label "$labels" --assignee "$assignee")
  echo "  $url  -> $assignee"
  gh project item-add "$PROJECT" --owner "$PROJECT_OWNER" --url "$url" >/dev/null
done < "$TSV"

echo "Готово."
