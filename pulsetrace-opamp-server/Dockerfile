FROM golang:1.24-alpine AS builder
WORKDIR /src
COPY go.mod go.sum* ./
RUN go mod download
COPY . .
RUN CGO_ENABLED=0 GOOS=linux go build -trimpath -ldflags="-s -w" -o /out/pulsetrace-opamp-server ./cmd/opamp-server

FROM gcr.io/distroless/static-debian12:nonroot
USER 65532:65532
COPY --from=builder /out/pulsetrace-opamp-server /usr/local/bin/pulsetrace-opamp-server
EXPOSE 4320 4321
ENTRYPOINT ["/usr/local/bin/pulsetrace-opamp-server"]
