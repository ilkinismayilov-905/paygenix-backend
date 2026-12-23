#!/bin/sh
# Starts nginx with the templates of this directory and checks what the access log keeps (T-165): the path of each
# request, but never the query string. Needs Docker; CI runs it in the frontend job.
set -eu
dir=$(cd "$(dirname "$0")" && pwd)
image=$(sed -n 's/^FROM \(nginx:.*\)$/\1/p' "$dir/../Dockerfile")

id=$(docker run -d -p 127.0.0.1::80 \
  -v "$dir/default.conf.template:/etc/nginx/templates/default.conf.template:ro" \
  -v "$dir/security-headers.conf.template:/etc/nginx/templates/security-headers.inc.template:ro" \
  -e BACKEND_URL=http://127.0.0.1:9 -e MEDIA_ORIGIN= -e EDGE_PROXY=127.0.0.1 \
  -e NGINX_ENVSUBST_FILTER='^(BACKEND_URL|MEDIA_ORIGIN|EDGE_PROXY)$' "$image")
trap 'docker rm -f "$id" >/dev/null' EXIT
url=http://$(docker port "$id" 80 | head -n 1)
for _ in 1 2 3 4 5 6 7 8 9 10; do
  curl --noproxy '*' -fsS -o /dev/null "$url/" 2>/dev/null && break
  sleep 1
done

curl --noproxy '*' -fsS -o /dev/null -e "$url/from-page?referred=hidden-value" "$url/security/sign-out?token=hidden-value"
curl --noproxy '*' -sS -o /dev/null "$url/api/v1/admin/users?query=hidden-value" # 502: there is no API here
sleep 1

log=$(docker logs "$id" 2>/dev/null | grep '^[0-9.]* - \[')
echo "$log"
fail() { echo "FAIL: $1" >&2; exit 1; }
case $log in *hidden-value*) fail "a query string is in the access log" ;; esac
for expected in '"GET /security/sign-out HTTP/1.1" 200' '"GET /api/v1/admin/users HTTP/1.1" 502' '/from-page"' 'rid='; do
  case $log in *"$expected"*) ;; *) fail "missing in the access log: $expected" ;; esac
done
echo OK
