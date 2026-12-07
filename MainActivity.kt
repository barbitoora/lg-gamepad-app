package com.example.lggamepad

import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.widget.*
import androidx.appcompat.app.AppCompatActivity
import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.JSch
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.ByteArrayOutputStream

class MainActivity : AppCompatActivity() {

    private lateinit var etIp: EditText
    private lateinit var etPass: EditText
    private lateinit var btnScan: Button
    private lateinit var tvStatus: TextView
    private lateinit var lvDevices: ListView

    private val foundDevices = mutableListOf<Pair<String, String>>()
    private lateinit var adapter: ArrayAdapter<String>
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(45, 70, 45, 45)
            setBackgroundColor(Color.parseColor("#121212"))
        }

        val title = TextView(this).apply {
            text = "🎮 LG TV Gamepad Connector"
            textSize = 22f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, 40)
        }

        val prefs = getSharedPreferences("tv_prefs", MODE_PRIVATE)

        etIp = EditText(this).apply {
            hint = "IP телевизора (192.168.0.196)"
            setText(prefs.getString("ip", "192.168.0.196"))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

        etPass = EditText(this).apply {
            hint = "Пароль SSH (alpine)"
            setText(prefs.getString("pass", "alpine"))
            setTextColor(Color.WHITE)
            setHintTextColor(Color.GRAY)
        }

        btnScan = Button(this).apply {
            text = "🔍 Найти геймпады на ТВ"
            setBackgroundColor(Color.parseColor("#A50034"))
            setTextColor(Color.WHITE)
            setPadding(20, 30, 20, 30)
        }

        tvStatus = TextView(this).apply {
            text = "1. Зажмите кнопку поиска на геймпаде (PS + Create)\n2. Нажмите кнопку выше"
            setTextColor(Color.LTGRAY)
            textSize = 15f
            setPadding(0, 30, 0, 30)
        }

        lvDevices = ListView(this).apply {
            setBackgroundColor(Color.parseColor("#1E1E1E"))
        }

        layout.addView(title)
        layout.addView(etIp)
        layout.addView(etPass)
        layout.addView(btnScan)
        layout.addView(tvStatus)
        layout.addView(lvDevices)
        setContentView(layout)

        adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, mutableListOf())
        lvDevices.adapter = adapter

        btnScan.setOnClickListener {
            val ip = etIp.text.toString().trim()
            val pass = etPass.text.toString().trim()
            prefs.edit().putString("ip", ip).putString("pass", pass).apply()
            scanDevices(ip, pass)
        }

        lvDevices.setOnItemClickListener { _, _, position, _ ->
            val (name, mac) = foundDevices[position]
            val ip = etIp.text.toString().trim()
            val pass = etPass.text.toString().trim()
            connectGamepad(ip, pass, name, mac)
        }
    }

    private fun scanDevices(ip: String, pass: String) {
        btnScan.isEnabled = false
        tvStatus.text = "⏳ Сканирую Bluetooth вокруг телевизора (4 сек)..."
        foundDevices.clear()
        adapter.clear()

        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val cmd = "luna-send -n 1 -f luna://com.webos.service.bluetooth2/adapter/startDiscovery '{}' && " +
                              "sleep 4 && " +
                              "luna-send -n 1 -f luna://com.webos.service.bluetooth2/device/getStatus '{}'"
                    executeSsh(ip, "root", pass, cmd)
                }

                val blocks = result.split("}\n{")
                for (raw in blocks) {
                    val jsonStr = (if (!raw.startsWith("{")) "{" else "") + raw + (if (!raw.endsWith("}")) "}" else "")
                    try {
                        val obj = JSONObject(jsonStr)
                        if (obj.has("devices")) {
                            val arr = obj.getJSONArray("devices")
                            for (i in 0 until arr.length()) {
                                val dev = arr.getJSONObject(i)
                                val name = dev.optString("name", "Неизвестное устройство")
                                val mac = dev.optString("address", "")
                                if (mac.isNotEmpty() && foundDevices.none { it.second == mac }) {
                                    foundDevices.add(name to mac)
                                    val icon = if (name.contains("Controller", true) || name.contains("Xbox", true)) "🎮" else "📱"
                                    adapter.add("$icon $name\n    MAC: $mac")
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }

                tvStatus.text = if (foundDevices.isEmpty()) {
                    "❌ Устройства не найдены. Проверьте, что индикатор на геймпаде мигает!"
                } else {
                    "✅ Нажмите на нужный геймпад для подключения:"
                }
            } catch (e: Exception) {
                tvStatus.text = "❌ Ошибка связи с ТВ: ${e.message}"
            } finally {
                btnScan.isEnabled = true
            }
        }
    }

    private fun connectGamepad(ip: String, pass: String, name: String, mac: String) {
        tvStatus.text = "🔗 Подключаю $name к телевизору..."
        scope.launch {
            try {
                val output = withContext(Dispatchers.IO) {
                    val cmd = """
                        luna-send -n 2 -f luna://com.webos.service.bluetooth2/adapter/pair '{"address":"$mac","subscribe":true}' && \
                        sleep 1 && \
                        luna-send -n 1 -f luna://com.webos.service.bluetooth2/hid/connect '{"address":"$mac"}'
                    """.trimIndent()
                    executeSsh(ip, "root", pass, cmd)
                }

                if (output.contains("\"returnValue\": true") || output.contains("\"returnValue\":true")) {
                    tvStatus.text = "🎉 Готово! Геймпад $name подключен к ТВ!"
                } else {
                    tvStatus.text = "⚠️ Ответ ТВ: $output"
                }
            } catch (e: Exception) {
                tvStatus.text = "❌ Ошибка подключения: ${e.message}"
            }
        }
    }

    private fun executeSsh(host: String, user: String, pass: String, command: String): String {
        val jsch = JSch()
        val session = jsch.getSession(user, host, 22)
        session.setPassword(pass)
        session.setConfig("StrictHostKeyChecking", "no")
        session.connect(5000)

        val channel = session.openChannel("exec") as ChannelExec
        channel.setCommand(command)
        val outputStream = ByteArrayOutputStream()
        channel.outputStream = outputStream
        channel.connect()

        while (!channel.isClosed) {
            Thread.sleep(100)
        }
        val response = outputStream.toString("UTF-8")
        channel.disconnect()
        session.disconnect()
        return response
    }

    override fun onDestroy() {
        super.onDestroy()
        scope.cancel()
    }
}
