FROM rust:1.100.1-slim-bookworm AS build
RUN apt-get update && apt-get install -y --no-install-recommends pkg-config libssl-dev cmake && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY server/ .
RUN --mount=type=cache,target=/usr/local/cargo/registry --mount=type=cache,target=/src/target \
    find crates -type f -name '*.rs' -exec touch {} + && \
    CARGO_PROFILE_RELEASE_DEBUG=0 CARGO_PROFILE_RELEASE_OPT_LEVEL=1 cargo build --locked --release -j 3 --bin youpu-demo --bin youpu-admin --bin campus --bin ai_daily && \
    mkdir /out && cp target/release/youpu-demo target/release/youpu-admin target/release/campus target/release/ai_daily /out/

# To build without GitHub access, pass --build-context lightpanda=<directory containing lightpanda>.
FROM scratch AS lightpanda
ADD https://github.com/lightpanda-io/browser/releases/download/1.0.11/lightpanda-x86_64-linux /lightpanda

FROM mcr.microsoft.com/playwright/python:v1.56.0-noble
WORKDIR /app
COPY infra/monitor/package-lock.json /tmp/lock.json
RUN python -c "import json,hashlib,base64,urllib.request,tarfile,io,pathlib; m=json.load(open('/tmp/lock.json'))['packages']['node_modules/echarts']; d=urllib.request.urlopen(m['resolved'],timeout=60).read(); assert m['integrity']=='sha512-'+base64.b64encode(hashlib.sha512(d).digest()).decode(); p=pathlib.Path('.local/admin-tools/node_modules/echarts/dist/echarts.min.js'); p.parent.mkdir(parents=True); p.write_bytes(tarfile.open(fileobj=io.BytesIO(d)).extractfile('package/dist/echarts.min.js').read())"
COPY --from=lightpanda --chmod=755 /lightpanda /usr/local/bin/lightpanda
RUN test "$(uname -m)" = x86_64 && \
    echo "8734662871929c56651670a4ce382d5a08e8aa701db5cff333fff8296a1ec120  /usr/local/bin/lightpanda" | sha256sum -c -
ENV YOUPU_CONTAINER=1 YOUPU_CHROMIUM=/ms-playwright/chromium-1194/chrome-linux/chrome
COPY --from=build /out/ /usr/local/bin/
COPY server/crates/admin/web/ server/crates/admin/web/
COPY --chmod=755 infra/linux/start.sh /usr/local/bin/start
RUN mkdir -p .local/school-mobile .local/school-rooms .local/school-walk .local/admin .local/collector-keys .local/monitor-history && chmod 700 .local/collector-keys .local/monitor-history && chown -R pwuser:pwuser .local
USER pwuser
ENTRYPOINT ["start"]
