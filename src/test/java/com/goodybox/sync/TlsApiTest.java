package com.goodybox.sync;

import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.DefaultHostnameVerifier;
import org.apache.hc.client5.http.ssl.SSLConnectionSocketFactory;
import org.bouncycastle.asn1.ASN1Encodable;
import org.bouncycastle.asn1.ASN1EncodableVector;
import org.bouncycastle.asn1.ASN1Encoding;
import org.bouncycastle.asn1.ASN1Integer;
import org.bouncycastle.asn1.DERBitString;
import org.bouncycastle.asn1.DERNull;
import org.bouncycastle.asn1.DEROctetString;
import org.bouncycastle.asn1.DERSequence;
import org.bouncycastle.asn1.DERTaggedObject;
import org.bouncycastle.asn1.pkcs.PKCSObjectIdentifiers;
import org.bouncycastle.asn1.x500.X500Name;
import org.bouncycastle.asn1.x509.AlgorithmIdentifier;
import org.bouncycastle.asn1.x509.BasicConstraints;
import org.bouncycastle.asn1.x509.Extension;
import org.bouncycastle.asn1.x509.Extensions;
import org.bouncycastle.asn1.x509.GeneralName;
import org.bouncycastle.asn1.x509.GeneralNames;
import org.bouncycastle.asn1.x509.SubjectPublicKeyInfo;
import org.bouncycastle.asn1.x509.Time;
import org.bouncycastle.util.io.pem.PemObject;
import org.bouncycastle.util.io.pem.PemWriter;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.math.BigInteger;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Signature;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Date;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * TLS 接线集成测试（deploy.md 承诺口径：GOODYBOX_SYNC_TLS_ENABLED/CERT/KEY 三变量齐备 → https 直出）。
 * 证书不落仓：测试内程序化生成自签名证书（CN=localhost，SAN 含 localhost/127.0.0.1），
 * PEM 证书 + PKCS#8 私钥写入临时目录，经 server.ssl 注入服务端；客户端从 PEM 构建
 * TrustManager/SSLContext 定制信任，完成真实 TLS 握手后请求 /api/v1/health。
 * 默认路径（不设环境变量 → ssl.enabled=false 明文 HTTP）由其余用例全绿回归保证。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
class TlsApiTest {

    @TempDir
    static Path certDir;

    private static File certFile;
    private static File keyFile;

    @LocalServerPort
    private int port;

    @BeforeAll
    static void generateCertAndKey() throws Exception {
        // RSA 密钥对走 JCA；bcprov 1.78 的 Certificate/TBSCertificate 构造器已私有化
        // （builder API 在未引入的 bcpkix），故用 ASN.1 原语手拼 DER 结构
        KeyPairGenerator keyGen = KeyPairGenerator.getInstance("RSA");
        keyGen.initialize(2048);
        KeyPair kp = keyGen.generateKeyPair();
        long now = System.currentTimeMillis();
        AlgorithmIdentifier sha256Rsa = new AlgorithmIdentifier(
                PKCSObjectIdentifiers.sha256WithRSAEncryption, DERNull.INSTANCE);
        X500Name subject = new X500Name("CN=localhost");
        GeneralNames san = new GeneralNames(new GeneralName[]{
                new GeneralName(GeneralName.dNSName, "localhost"),
                new GeneralName(GeneralName.iPAddress, "127.0.0.1")});
        Extensions extensions = new Extensions(new Extension[]{
                new Extension(Extension.subjectAlternativeName, false,
                        new DEROctetString(san.getEncoded(ASN1Encoding.DER))),
                new Extension(Extension.basicConstraints, true,
                        new DEROctetString(new BasicConstraints(true).getEncoded(ASN1Encoding.DER)))});
        // TBSCertificate：[0]版本v3 + 序列号 + 签名算法 + 发方 + 有效期 + 收方 + 公钥 + [3]扩展
        ASN1EncodableVector tbs = new ASN1EncodableVector();
        tbs.add(new DERTaggedObject(true, 0, new ASN1Integer(2L)));
        tbs.add(new ASN1Integer(BigInteger.valueOf(now)));
        tbs.add(sha256Rsa);
        tbs.add(subject);
        tbs.add(new DERSequence(new ASN1Encodable[]{
                new Time(new Date(now - 86_400_000L)), new Time(new Date(now + 3650L * 86_400_000L))}));
        tbs.add(subject);
        tbs.add(SubjectPublicKeyInfo.getInstance(kp.getPublic().getEncoded()));
        tbs.add(new DERTaggedObject(true, 3, extensions));
        // 自签：SHA256withRSA 签 TBS DER，套 Certificate 外层（SEQUENCE{tbs, 算法, 签名}）
        Signature signer = Signature.getInstance("SHA256withRSA");
        signer.initSign(kp.getPrivate());
        signer.update(new DERSequence(tbs).getEncoded(ASN1Encoding.DER));
        ASN1EncodableVector cert = new ASN1EncodableVector();
        cert.add(new DERSequence(tbs));
        cert.add(sha256Rsa);
        cert.add(new DERBitString(signer.sign()));
        certFile = writePem("CERTIFICATE", new DERSequence(cert).getEncoded(ASN1Encoding.DER));
        keyFile = writePem("PRIVATE KEY", kp.getPrivate().getEncoded()); // JCA 默认即 PKCS#8
    }

    private static File writePem(String label, byte[] der) throws IOException {
        File file = new File(certDir.toFile(), label.toLowerCase().replace(' ', '-') + ".pem");
        try (PemWriter pem = new PemWriter(new OutputStreamWriter(
                Files.newOutputStream(file.toPath()), StandardCharsets.US_ASCII))) {
            pem.writeObject(new PemObject(label, der));
        }
        return file;
    }

    @DynamicPropertySource
    static void tlsProperties(DynamicPropertyRegistry registry) {
        // 独立 https 上下文 + 独立 H2 库名，与其他测试共享的明文上下文互不干扰
        registry.add("server.ssl.enabled", () -> "true");
        registry.add("server.ssl.certificate", () -> certFile.getAbsolutePath());
        registry.add("server.ssl.certificate-private-key", () -> keyFile.getAbsolutePath());
        registry.add("spring.datasource.url",
                () -> "jdbc:h2:mem:sync-test-tls;MODE=MySQL;CASE_INSENSITIVE_IDENTIFIERS=TRUE");
    }

    @Test
    void healthOverHttps() throws Exception {
        // 客户端只信任测试生成的自签证书：PEM → KeyStore → TrustManager → SSLContext
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        X509Certificate cert = (X509Certificate) factory.generateCertificate(
                new ByteArrayInputStream(Files.readAllBytes(certFile.toPath())));
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        trust.setCertificateEntry("goodybox-tls", cert);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext sslContext = SSLContext.getInstance("TLS");
        sslContext.init(null, tmf.getTrustManagers(), null);
        // 复用 AbstractApiTest 同款 Apache HttpClient5 工厂，挂自建信任上下文
        org.apache.hc.client5.http.classic.HttpClient client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setSSLSocketFactory(new SSLConnectionSocketFactory(sslContext, new DefaultHostnameVerifier()))
                        .build())
                .build();
        // 注意：TestRestTemplate(RestTemplateBuilder) 会把 HttpComponents 类型的工厂替换为
        // 自建的默认实例（走 JVM 默认信任库，自签证书握手必败），故用透传工厂类型保住自建信任
        ClientHttpRequestFactory trusted = new ClientHttpRequestFactory() {
            private final ClientHttpRequestFactory delegate = new HttpComponentsClientHttpRequestFactory(client);

            @Override
            public ClientHttpRequest createRequest(URI uri, HttpMethod method) throws IOException {
                return delegate.createRequest(uri, method);
            }
        };
        TestRestTemplate https = new TestRestTemplate(new RestTemplateBuilder().requestFactory(() -> trusted));
        ResponseEntity<String> resp = https.getForEntity(
                "https://localhost:" + port + "/api/v1/health", String.class);
        assertEquals(200, resp.getStatusCode().value());
        assertTrue(resp.getBody().contains("\"ok\":true"), "响应体非预期：" + resp.getBody());
    }
}
