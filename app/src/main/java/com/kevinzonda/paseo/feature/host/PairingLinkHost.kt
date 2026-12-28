package com.kevinzonda.paseo.feature.host

import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.kevinzonda.paseo.PaseoModel
import com.kevinzonda.paseo.core.network.Host
import com.kevinzonda.paseo.design.*
import com.kevinzonda.paseo.id
import com.kevinzonda.paseo.ui
import java.net.URI

@Composable
internal fun PairingLinkHost(m: PaseoModel) {
    val review = m.pairing
    val endpoint = review.pending ?: return
    val close: () -> Unit = { review.consume(endpoint) }
    Sheet(ui("核对配对链接"), close) {
        val relay = remember(endpoint) { URI(endpoint.url) }
        val fingerprint = remember(endpoint) {
            endpoint.fingerprint()
        }
        var name by remember(endpoint) { mutableStateOf("") }
        var password by remember(endpoint) { mutableStateOf("") }
        val busy = m.sending || m.uploading || m.tabs.submitting
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Hint(ui("请向发送者核对主机和公钥指纹。仅在信任该主机时继续。"))
            Text(ui("主机 ID {0}", endpoint.id))
            Text(ui("中继 {0}://{1}", relay.scheme, relay.rawAuthority))
            Hint(ui("主机公钥指纹（SHA-256）\n{0}", fingerprint))
            Field(name, ui("主机名称（可选）")) { name = it }
            when {
                endpoint.invite.isNotEmpty() -> Hint(ui("链接包含邀请，连接时会向主机提交邀请。"))
                endpoint.password.isNotEmpty() -> Hint(ui("连接时会使用链接中的主机密码。"))
                else -> Field(password, ui("主机密码（如有）"), secret = true) { password = it }
            }
            val existing = matchingHost(m, endpoint)
            if (m.active != null) Hint(ui("继续将切换到新主机，连接成功后保存。其他主机会保持连接。"))
            if (busy) Hint(ui("请等待发送或上传完成。"))
            Cta(ui("添加并连接"), !busy) {
                if (!m.sending && !m.uploading && !m.tabs.submitting && review.consume(endpoint)) {
                    val target = endpoint.copy(password = password.ifEmpty { endpoint.password })
                    m.act {
                        val host = existing?.withRoute(target)?.copy(alias = name.trim().ifBlank { existing.alias })
                            ?: Host.create(name, target)
                        m.connect(host, explicit = true)
                    }
                }
            }
            LinkButton(onClick = close, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(ui("取消"))
            }
        }
    }
}
