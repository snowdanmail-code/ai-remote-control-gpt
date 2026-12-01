package com.example.airemote

import org.apache.ftpserver.FtpServerFactory
import org.apache.ftpserver.listener.ListenerFactory
import org.apache.ftpserver.ssl.SslConfigurationFactory
import org.apache.ftpserver.usermanager.PropertiesUserManagerFactory
import org.apache.ftpserver.usermanager.impl.BaseUser
import org.apache.ftpserver.usermanager.impl.WritePermission
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.UUID

class SnowdenFtpsLoopbackTest {
    @Test fun approvedFtpsPublishesListsAndRetrievesWithoutDuplicating() {
        val root = Files.createTempDirectory("snowden-ftps").toFile()
        val data = File(root, "data").apply { mkdir() }
        val keystore = File(root, "loopback.p12")
        val password = UUID.randomUUID().toString()
        val trustPath = "javax.net.ssl.trustStore"
        val trustPassword = "javax.net.ssl.trustStorePassword"
        val oldPath = System.getProperty(trustPath)
        val oldPassword = System.getProperty(trustPassword)
        val generator = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").absolutePath,
            "-genkeypair", "-alias", "localhost", "-keyalg", "RSA", "-keysize", "2048",
            "-validity", "1", "-storetype", "PKCS12", "-keystore", keystore.path,
            "-storepass", password, "-dname", "CN=localhost", "-ext", "SAN=dns:localhost")
            .redirectErrorStream(true).start()
        try {
            generator.inputStream.use { it.readBytes() }
            check(generator.waitFor() == 0) { "Temporary test certificate could not be created" }

            // The test JVM trusts this one fixture. Android's trust configuration is unmodified.
            System.setProperty(trustPath, keystore.path)
            System.setProperty(trustPassword, password)
            val serverFactory = FtpServerFactory().apply {
                userManager = PropertiesUserManagerFactory().apply {
                    setFile(File(root, "fixture-users.properties").apply { createNewFile() })
                }.createUserManager()
            }
            val port = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { it.localPort }
            val listener = ListenerFactory().apply {
                serverAddress = "127.0.0.1"
                this.port = port
                setImplicitSsl(false)
                setSslConfiguration(SslConfigurationFactory().apply {
                    setKeystoreFile(keystore)
                    setKeystoreType("PKCS12")
                    setKeyPassword(password)
                    setKeystorePassword(password)
                }.createSslConfiguration())
            }
            serverFactory.addListener("default", listener.createListener())
            serverFactory.userManager.save(BaseUser().apply {
                name = "fixture-user"
                this.password = password
                homeDirectory = data.path
                authorities = listOf(WritePermission())
            })
            val server = serverFactory.createServer()
            server.start()
            try {
                val transport = T043FtpsTransport(T043FtpsEndpoint("localhost", port, approved = true),
                    T043FtpsCredentials { use -> use("fixture-user", password) })
                val header = T043SyncProtocol.Header(
                    "sender", "signing", 1, "receiver", "encryption", 1,
                    "sender", "receiver", "test-stream", "test-message", 1, "test/payload",
                    "a".repeat(64), "b".repeat(64))
                val packet = T043SyncProtocol.encode(T043SyncProtocol.Packet(
                    header, ByteArray(32), ByteArray(64) { it.toByte() }, ByteArray(64)))
                transport.publish(header, packet)
                transport.publish(header, packet)
                val remote = transport.list("receiver", "test-stream").single()
                assertArrayEquals(packet, transport.fetch(remote))
            } finally {
                server.stop()
            }
        } finally {
            if (oldPath == null) System.clearProperty(trustPath)
            else System.setProperty(trustPath, oldPath)
            if (oldPassword == null) System.clearProperty(trustPassword)
            else System.setProperty(trustPassword, oldPassword)
            root.deleteRecursively()
        }
    }
}
