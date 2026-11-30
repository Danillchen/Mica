use std::io;
use std::sync::Mutex;
use tokio_rustls::rustls::{CertificateError as Cert, Error as Tls};

#[derive(Default)]
pub struct Trace(Mutex<Vec<String>>);

impl Trace {
    pub fn note(&self, code: impl Into<String>) {
        let code = code.into();
        let mut entries = self.0.lock().unwrap_or_else(|e| e.into_inner());
        if entries.len() < 32 && !entries.contains(&code) { entries.push(code); }
    }
    pub fn snapshot(&self) -> String {
        self.0.lock().unwrap_or_else(|e| e.into_inner()).join(" ")
    }
}

pub fn io_reason(stage: &str, e: &io::Error) -> String {
    if let Some(Tls::InvalidCertificate(c)) = e.get_ref().and_then(|v| v.downcast_ref::<Tls>()) {
        let reason = match c {
            Cert::BadEncoding => "BAD_ENCODING",
            Cert::UnhandledCriticalExtension => "UNHANDLED_CRITICAL_EXTENSION",
            Cert::UnknownIssuer => "UNKNOWN_ISSUER",
            Cert::Expired | Cert::ExpiredContext { .. } => "EXPIRED",
            Cert::NotValidYet | Cert::NotValidYetContext { .. } => "NOT_YET_VALID",
            Cert::NotValidForName | Cert::NotValidForNameContext { .. } => "NAME_MISMATCH",
            Cert::InvalidPurpose | Cert::InvalidPurposeContext { .. } => "INVALID_PURPOSE",
            Cert::BadSignature => "BAD_SIGNATURE",
            Cert::UnsupportedSignatureAlgorithmContext { .. } |
            Cert::UnsupportedSignatureAlgorithmForPublicKeyContext { .. } => "UNSUPPORTED_SIGNATURE",
            Cert::Revoked => "REVOKED",
            Cert::Other(inner) => match inner.0.to_string().as_str() {
                "CaUsedAsEndEntity" => "CA_USED_AS_END_ENTITY",
                "EndEntityUsedAsCa" => "END_ENTITY_USED_AS_CA",
                "InvalidSerialNumber" => "INVALID_SERIAL_NUMBER",
                "MalformedExtensions" => "MALFORMED_EXTENSIONS",
                "NameConstraintViolation" => "NAME_CONSTRAINT_VIOLATION",
                _ => "OTHER_CERTIFICATE_ERROR",
            },
            _ => "OTHER_CERTIFICATE_ERROR",
        };
        return format!("CERTIFICATE.{reason}");
    }
    if let Some(tls) = e.get_ref().and_then(|v| v.downcast_ref::<Tls>()) {
        return match tls {
            Tls::AlertReceived(alert) => format!("TLS.ALERT.{alert:?}"),
            Tls::InvalidMessage(reason) => format!("TLS.INVALID_MESSAGE.{:?}", std::mem::discriminant(reason)),
            Tls::NoCertificatesPresented => "CERTIFICATE.NONE".into(),
            _ => "TLS.PROTOCOL_ERROR".into(),
        };
    }
    format!("{stage}.{:?}.os{}", e.kind(), e.raw_os_error().unwrap_or(0))
}


#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn maps_error_without_remote_text() {
        let error = io::Error::new(io::ErrorKind::InvalidData, Tls::InvalidCertificate(Cert::UnknownIssuer));
        assert_eq!(io_reason("TLS", &error), "CERTIFICATE.UNKNOWN_ISSUER");
        let error = io::Error::new(io::ErrorKind::UnexpectedEof, "private fixture marker");
        assert_eq!(io_reason("HEADER", &error), "HEADER.UnexpectedEof.os0");
    }
}
