FROM node:22-alpine AS web-builder

WORKDIR /src/web
COPY web/package.json web/package-lock.json* ./
RUN if [ -f package-lock.json ]; then npm ci; else npm install; fi
COPY web/ ./
RUN npm run build

FROM golang:1.24-alpine AS go-builder

WORKDIR /src/server
COPY server/go.mod server/go.sum* ./
RUN go mod download
COPY server/*.go ./
COPY --from=web-builder /src/server/webdist ./webdist
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/kuda-server .

FROM alpine:3.21

RUN apk add --no-cache ca-certificates tzdata && \
    adduser -D -u 10001 kuda && \
    mkdir -p /data && chown kuda:kuda /data
COPY --from=go-builder /out/kuda-server /usr/local/bin/kuda-server

USER kuda
ENV KUDA_PORT=8080 \
    KUDA_DB_PATH=/data/kuda.db

VOLUME ["/data"]
EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=5s --retries=3 \
    CMD wget -q -O - http://127.0.0.1:${KUDA_PORT}/health >/dev/null 2>&1 || exit 1

ENTRYPOINT ["/usr/local/bin/kuda-server"]
