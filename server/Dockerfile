FROM rust:1.100.1-slim-bookworm@sha256:47145dcd375f5f2a29b245a79009b5a341c6001cf42e9bff5f5e5ab9f4abf16a AS build
WORKDIR /build
COPY Cargo.toml Cargo.lock ./
COPY crates ./crates
COPY migrations ./migrations
RUN --mount=type=cache,target=/usr/local/cargo/registry \
    --mount=type=cache,target=/build/target \
    cargo build --release --locked --jobs 5 -p app && cp target/release/app /aihelper

FROM debian:bookworm-slim@sha256:8fc23199a66929a35c183c2592c022cd5a99f07fd512fc0e1b9cee4b7329fe2c
WORKDIR /srv/server
COPY --from=build /aihelper /usr/local/bin/aihelper
COPY sources.toml ./
USER 10001:10001
ENV AIHELPER_CONTAINER=1
ENTRYPOINT ["/usr/local/bin/aihelper"]
