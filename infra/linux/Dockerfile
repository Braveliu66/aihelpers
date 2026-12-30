FROM rust:1.100.1-slim-bookworm AS build
RUN apt-get update && apt-get install -y --no-install-recommends pkg-config libssl-dev cmake && rm -rf /var/lib/apt/lists/*
WORKDIR /src
COPY server/ .
RUN --mount=type=cache,target=/usr/local/cargo/registry --mount=type=cache,target=/src/target \
    find crates -type f -name '*.rs' -exec touch {} + && \
    CARGO_PROFILE_RELEASE_DEBUG=0 CARGO_PROFILE_RELEASE_OPT_LEVEL=1 cargo build --locked --release -j 3 --bin youpu-demo --bin youpu-admin --bin campus --bin ai_daily && \
    mkdir /out && cp target/release/youpu-demo target/release/youpu-admin target/release/campus target/release/ai_daily /out/

FROM mcr.microsoft.com/playwright/python:v1.56.0-noble
WORKDIR /app
COPY infra/monitor/package-lock.json /tmp/lock.json
RUN python -c "import json,hashlib,base64,urllib.request,tarfile,io,pathlib; m=json.load(open('/tmp/lock.json'))['packages']['node_modules/echarts']; d=urllib.request.urlopen(m['resolved'],timeout=60).read(); assert m['integrity']=='sha512-'+base64.b64encode(hashlib.sha512(d).digest()).decode(); p=pathlib.Path('.local/admin-tools/node_modules/echarts/dist/echarts.min.js'); p.parent.mkdir(parents=True); p.write_bytes(tarfile.open(fileobj=io.BytesIO(d)).extractfile('package/dist/echarts.min.js').read())"
ENV YOUPU_CONTAINER=1 YOUPU_CHROMIUM=/ms-playwright/chromium-1194/chrome-linux/chrome
COPY --from=build /out/ /usr/local/bin/
COPY server/crates/admin/web/ server/crates/admin/web/
COPY --chmod=755 infra/linux/start.sh /usr/local/bin/start
RUN mkdir -p .local/school-mobile .local/school-rooms .local/school-walk .local/admin .local/collector-keys && chmod 700 .local/collector-keys && chown -R pwuser:pwuser .local
USER pwuser
ENTRYPOINT ["start"]
