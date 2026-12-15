package com.example.wirelessmetricscollector

import android.util.Log
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import java.util.concurrent.TimeUnit

// Envia mensagens para um tópico ROS 2 através do rosbridge (WebSocket)
// e conversa com o coordenador JSERD (comandos e respostas).
class RosPublisher(
    private val url: String,                      // ex.: ws://localhost:9090
    private val topico: String,                   // ex.: /tb1/ble
    private val aoMudarEstado: (String) -> Unit   // avisa a tela sobre o estado da conexão
) {
    // Tópicos do coordenador, derivados do tópico de leituras
    private val topicoComandos = "$topico/commands"   // coordenador -> app
    private val topicoRespostas = "$topico/replies"   // app -> coordenador

    private val cliente = OkHttpClient.Builder()
        .pingInterval(5, TimeUnit.SECONDS)        // detecta conexão morta
        .build()

    private var ws: WebSocket? = null
    @Volatile private var encerrado = false
    @Volatile var conectado = false
        private set

    // Abre a conexão com o rosbridge
    fun conectar() {
        encerrado = false
        aoMudarEstado("conectando...")

        val pedido = Request.Builder().url(url).build()
        ws = cliente.newWebSocket(pedido, object : WebSocketListener() {

            override fun onOpen(webSocket: WebSocket, response: Response) {
                conectado = true
                // Anuncia o tópico de leituras/eventos
                val anuncio = JSONObject()
                    .put("op", "advertise")
                    .put("topic", topico)
                    .put("type", "std_msgs/msg/String")
                webSocket.send(anuncio.toString())

                // Anuncia o tópico de respostas ao coordenador
                val anuncioRespostas = JSONObject()
                    .put("op", "advertise")
                    .put("topic", topicoRespostas)
                    .put("type", "std_msgs/msg/String")
                webSocket.send(anuncioRespostas.toString())

                // Assina o tópico de comandos do coordenador.
                // Como fica no onOpen, é refeito a cada reconexão.
                val assinatura = JSONObject()
                    .put("op", "subscribe")
                    .put("topic", topicoComandos)
                    .put("type", "std_msgs/msg/String")
                webSocket.send(assinatura.toString())

                aoMudarEstado("conectado")
            }

            // Mensagens que chegam do rosbridge (comandos do coordenador)
            override fun onMessage(webSocket: WebSocket, text: String) {
                try {
                    val json = JSONObject(text)
                    if (json.optString("op") == "publish" && json.optString("topic") == topicoComandos) {
                        val dados = json.getJSONObject("msg").getString("data")
                        Log.d("RosCmd", "comando recebido: $dados")

                        // TEMPORÁRIO (teste do card 1): devolve o comando como eco.
                        // No card 2 isto vira a resposta "recebido" do contrato.
                        val enviou = publicarResposta(JSONObject().put("eco", dados))
                        Log.d("RosCmd", "eco enviado em $topicoRespostas: $enviou")
                    }
                } catch (e: Exception) {
                    Log.w("RosCmd", "mensagem inválida do rosbridge: $text", e)
                }
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                conectado = false
                aoMudarEstado("sem conexão (${t.message}). Tentando de novo...")
                tentarReconectar()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                conectado = false
                aoMudarEstado("desconectado")
            }
        })
    }

    // Tenta reconectar após 2 segundos (a menos que tenha sido encerrado de propósito)
    private fun tentarReconectar() {
        if (encerrado) return
        Thread {
            Thread.sleep(2000)
            if (!encerrado) conectar()
        }.start()
    }

    // Publica um JSON no tópico de leituras/eventos. Devolve false se não estiver conectado.
    fun publicar(dados: JSONObject): Boolean {
        val w = ws ?: return false
        if (!conectado) return false

        val mensagem = JSONObject()
            .put("op", "publish")
            .put("topic", topico)
            .put("msg", JSONObject().put("data", dados.toString()))
        return w.send(mensagem.toString())
    }

    // Publica uma resposta ao coordenador. Devolve false se não estiver conectado.
    fun publicarResposta(dados: JSONObject): Boolean {
        val w = ws ?: return false
        if (!conectado) return false

        val mensagem = JSONObject()
            .put("op", "publish")
            .put("topic", topicoRespostas)
            .put("msg", JSONObject().put("data", dados.toString()))
        return w.send(mensagem.toString())
    }

    // Fecha a conexão de propósito (sem reconectar)
    fun encerrar() {
        encerrado = true
        ws?.send(JSONObject().put("op", "unsubscribe").put("topic", topicoComandos).toString())
        ws?.send(JSONObject().put("op", "unadvertise").put("topic", topicoRespostas).toString())
        ws?.send(JSONObject().put("op", "unadvertise").put("topic", topico).toString())
        ws?.close(1000, "fim")
        ws = null
        conectado = false
    }
}