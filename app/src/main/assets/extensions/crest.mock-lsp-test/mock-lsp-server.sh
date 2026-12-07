#!/bin/sh
# Minimal POSIX-sh mock LSP server for Void Rootfs end-to-end verification.
# Implements Content-Length framed JSON-RPC 2.0:
# initialize, initialized, textDocument/didOpen, textDocument/completion, shutdown, exit.

send_frame() {
  body="$1"
  len=$(printf '%s' "$body" | wc -c | tr -d ' ')
  printf 'Content-Length: %s\r\n\r\n%s' "$len" "$body"
}

printf '[mock-lsp] started in Void Rootfs (pid=%s)\n' "$$" >&2

shutdown_seen=0

while true; do
  content_length=0
  while IFS= read -r line; do
    line=$(printf '%s' "$line" | tr -d '\r')
    if [ -z "$line" ]; then
      break
    fi
    case "$line" in
      Content-Length:*|content-length:*)
        content_length=$(printf '%s' "$line" | sed 's/[^0-9]//g')
        ;;
    esac
  done

  if [ -z "$content_length" ] || [ "$content_length" -le 0 ] 2>/dev/null; then
    # EOF or invalid header
    break
  fi

  payload=$(dd bs=1 count="$content_length" 2>/dev/null)
  if [ -z "$payload" ]; then
    break
  fi

  printf '[mock-lsp] recv: %s\n' "$payload" >&2

  # Extract numeric JSON-RPC id if present
  req_id=$(printf '%s' "$payload" | sed -n 's/.*"id":\([0-9][0-9]*\).*/\1/p')

  case "$payload" in
    *'"method":"initialize"'*)
      if [ -n "$req_id" ]; then
        send_frame "{\"jsonrpc\":\"2.0\",\"id\":$req_id,\"result\":{\"capabilities\":{\"completionProvider\":{\"triggerCharacters\":[\".\"]}}}}"
      fi
      ;;
    *'"method":"initialized"'*)
      printf '[mock-lsp] initialized handshake complete\n' >&2
      ;;
    *'"method":"textDocument/didOpen"'*)
      printf '[mock-lsp] didOpen recorded\n' >&2
      ;;
    *'"method":"textDocument/completion"'*)
      if [ -n "$req_id" ]; then
        send_frame "{\"jsonrpc\":\"2.0\",\"id\":$req_id,\"result\":{\"isIncomplete\":false,\"items\":[{\"label\":\"crestMockCompletion\",\"kind\":2,\"detail\":\"Mock LSP (Void Rootfs)\",\"insertText\":\"crestMockCompletion\"},{\"label\":\"crestLspConnected\",\"kind\":5,\"detail\":\"Universal LSP Pipeline\",\"insertText\":\"crestLspConnected\"},{\"label\":\"crestVoidRootfsOk\",\"kind\":12,\"detail\":\"PRoot stdio verified\",\"insertText\":\"crestVoidRootfsOk\"}]}}"
      fi
      ;;
    *'"method":"shutdown"'*)
      shutdown_seen=1
      if [ -n "$req_id" ]; then
        send_frame "{\"jsonrpc\":\"2.0\",\"id\":$req_id,\"result\":null}"
      fi
      ;;
    *'"method":"exit"'*)
      printf '[mock-lsp] exiting (shutdown=%s)\n' "$shutdown_seen" >&2
      exit 0
      ;;
  esac
done
