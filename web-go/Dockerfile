FROM --platform=$BUILDPLATFORM node:24-bookworm-slim AS ui
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci --ignore-scripts --no-audit --no-fund
COPY web/admin ./admin
COPY web/shared ./shared
RUN --network=none npm run build:admin

FROM --platform=$BUILDPLATFORM golang:1.26-bookworm AS build
WORKDIR /src/web-go
COPY web-go/go.mod web-go/go.sum ./
RUN go mod download && go mod verify
COPY web-go/*.go ./
COPY web/migrations /src/web/migrations
ENV CGO_ENABLED=0 GOMAXPROCS=4
RUN --network=none --mount=type=cache,target=/root/.cache/go-build go test -v -timeout 90s -trimpath ./...
ARG TARGETOS TARGETARCH
RUN --network=none --mount=type=cache,target=/root/.cache/go-build GOOS=$TARGETOS GOARCH=$TARGETARCH go build -trimpath -ldflags="-s -w" -o /out/cloudtv . && mkdir -p /out/rootfs/data && chmod 700 /out/rootfs/data

FROM scratch
COPY --from=build /etc/ssl/certs/ca-certificates.crt /etc/ssl/certs/
# Copy data as a child so its 0700 mode survives creation of the mount point.
COPY --from=build --chown=65532:65532 /out/rootfs/ /
COPY --from=build /out/cloudtv /cloudtv
COPY --from=ui /src/web/dist/admin /admin
COPY web/migrations /migrations
ENV DATA_DIR=/data ADMIN_DIR=/admin MIGRATIONS_DIR=/migrations LISTEN_ADDR=:8080
USER 65532:65532
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=5s CMD ["/cloudtv","healthcheck"]
ENTRYPOINT ["/cloudtv"]
