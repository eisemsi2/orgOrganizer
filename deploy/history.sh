# For charters.sh and org.sh, which load this: the history of changes next to the org file (ADR-0034). It needs $file.
history="${file%.yaml}"
history="${history%.yml}.history.jsonl"
at="$(date +%Y-%m-%dT%H:%M:%S%z | sed 's/..$/:&/')" who=""

encoded() { printf '%s' "$1" | base64 | tr -d '\n'; }   # so that ü arrives as ü in any terminal

# A container sees neither of the two files, so it gets one after the other, and the size of the first.
history_and_file() { if [ -e "$history" ]; then cat "$history" "$file"; else cat "$file"; fi; }
history_size() { if [ -e "$history" ]; then wc -c < "$history" | tr -d ' '; else echo 0; fi; }

# Prepares the history next to the old one, so that a full disk can't destroy that. Whoever can't read the file can't read this either.
next_history() {
  if [ -e "$history" ]; then cp -p "$history" "$history.new"; else cp -p "$file" "$history.new"; fi && cat > "$history.new"
}

# The name that the history shows. Whoever can read the file sees it.
name_yourself() {
  who="$(git -C "$(dirname "$file")" config user.name 2>/dev/null)" || who=""
  [ -z "$who" ] || return 0
  printf 'Your name, for the history of changes in %s > ' "$history"
  read -r who || who=""
}
