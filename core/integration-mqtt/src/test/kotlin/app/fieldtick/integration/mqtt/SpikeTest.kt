package app.fieldtick.integration.mqtt

import com.hivemq.client.mqtt.MqttClient
import com.hivemq.embedded.EmbeddedHiveMQ
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class SpikeTest {
    @Test fun connectAndPublish() {
        val dir = Files.createTempDirectory("hmq")
        val port = java.net.ServerSocket(0).use { it.localPort }
        Files.createDirectories(dir.resolve("conf")); Files.createDirectories(dir.resolve("data")); Files.createDirectories(dir.resolve("ext"))
        Files.writeString(dir.resolve("conf/config.xml"), """
            <hivemq><listeners><tcp-listener><port>$port</port><bind-address>127.0.0.1</bind-address></tcp-listener></listeners>
            <persistence><mode>in-memory</mode></persistence><anonymous-usage-statistics><enabled>false</enabled></anonymous-usage-statistics></hivemq>
        """.trimIndent())
        val hmq = EmbeddedHiveMQ.builder().withConfigurationFolder(dir.resolve("conf")).withDataFolder(dir.resolve("data")).withExtensionsFolder(dir.resolve("ext")).build()
        hmq.start().join()
        val c = MqttClient.builder().useMqttVersion3().identifier("t").serverHost("127.0.0.1").serverPort(port).buildAsync()
        c.connect().get(10, TimeUnit.SECONDS)
        c.publishWith().topic("a/b").payload("x".toByteArray()).send().get(10, TimeUnit.SECONDS)
        c.disconnect().get()
        hmq.stop().join()
    }
}
