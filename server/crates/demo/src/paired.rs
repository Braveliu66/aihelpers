//! 只有专用配对 CA 签发的设备证书可在此入口通过 TLS 握手。
use super::auth::Accounts;
use axum::{Json, extract::State, http::StatusCode};
use axum_server::tls_rustls::RustlsConfig;
use rustls::{
    RootCertStore, ServerConfig,
    pki_types::{CertificateDer, PrivatePkcs8KeyDer, pem::PemObject},
    server::WebPkiClientVerifier,
};
use std::{
    error::Error,
    ffi::OsString,
    net::{Ipv4Addr, SocketAddr},
    path::PathBuf,
    time::Duration,
};

pub async fn health(State(state): State<Accounts>) -> Result<Json<serde_json::Value>, StatusCode> {
    match tokio::time::timeout(
        Duration::from_secs(2),
        sqlx::query("SELECT 1").execute(&state.db),
    )
    .await
    {
        Ok(Ok(_)) => Ok(Json(serde_json::json!({"ok":true}))),
        _ => Err(StatusCode::SERVICE_UNAVAILABLE),
    }
}

pub fn load(
    container: bool,
    usb: bool,
    probe: bool,
    dir: Option<OsString>,
) -> Result<Option<(SocketAddr, RustlsConfig)>, Box<dyn Error>> {
    let Some(dir) = dir.map(PathBuf::from) else {
        if container {
            return Err("Container requires YOUPU_PUBLIC_DIR".into());
        }
        return Ok(None);
    };
    if !dir.is_absolute() || probe || usb == container {
        return Err("Pairing requires an absolute path and either USB or container mode".into());
    }
    let host = if container {
        if !cfg!(target_os = "linux") {
            return Err("Container mode requires Linux".into());
        }
        Ipv4Addr::UNSPECIFIED
    } else {
        Ipv4Addr::LOCALHOST
    };

    let mut roots = RootCertStore::empty();
    roots.add(CertificateDer::from_pem_file(dir.join("client-ca.pem"))?)?;
    #[expect(
        deprecated,
        reason = "沿用 USB 服务现有的 rustls ring 提供者，未支持后量子算法"
    )]
    let provider = std::sync::Arc::new(rustls::crypto::ring::default_provider());
    let verifier =
        WebPkiClientVerifier::builder_with_provider(roots.into(), provider.clone()).build()?;
    let certs = CertificateDer::pem_file_iter(dir.join("server.pem"))?.collect::<Result<_, _>>()?;
    let key = PrivatePkcs8KeyDer::from_pem_file(dir.join("key.pem"))?;
    let mut config = ServerConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()?
        .with_client_cert_verifier(verifier)
        .with_single_cert(certs, key.into())?;
    config.alpn_protocols = vec![b"h2".to_vec(), b"http/1.1".to_vec()];
    Ok(Some((
        (host, 18772).into(),
        RustlsConfig::from_config(config.into()),
    )))
}

#[test]
fn private_by_default_and_never_fall_back_to_unpaired_tls() {
    assert!(load(false, false, false, None).unwrap().is_none());
    assert!(load(false, true, false, None).unwrap().is_none());
    assert!(load(true, false, false, None).is_err());
    let dir = || Some(std::env::temp_dir().into_os_string());
    assert!(load(false, false, false, dir()).is_err());
    assert!(load(true, true, false, dir()).is_err());
    assert!(load(false, true, true, dir()).is_err());
    assert!(load(false, true, false, Some("relative".into())).is_err());
}
