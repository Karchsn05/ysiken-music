TEST-ONLY self-signed PKCS12 keystore for MockWebServer TLS tests.

Alias: ysiken-test
Password: changeit
Subject: CN=music.youtube.com, O=Ysiken Test, C=TR
SAN: music.youtube.com, localhost, 127.0.0.1

This key material is NOT a production secret. It exists only so
V103NetworkAndJamAdversarialTest can exercise the real https:// redirect
path of CookieHostGuardInterceptor without network access. It must never be
trusted or shipped by the application.
