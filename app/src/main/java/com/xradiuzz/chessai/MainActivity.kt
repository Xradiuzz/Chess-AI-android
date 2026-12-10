package com.xradiuzz.chessai

import android.os.Bundle
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

private val Bg = Color(0xFF0B0F14)
private val Panel = Color(0xFF151C25)
private val Muted = Color(0xFF8D9AAA)
private val Accent = Color(0xFFB8F36B)
private val LightSquare = Color(0xFFE1E7D7)
private val DarkSquare = Color(0xFF657D70)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            ChessAiHome(onLaunchCoach = {
                if (!Settings.canDrawOverlays(this@MainActivity)) {
                    val permissionIntent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:${packageName}")
                    )
                    startActivity(permissionIntent)
                } else {
                    startService(Intent(this@MainActivity, ChessOverlayService::class.java))
                }
            })
        }
    }
}

@Composable
private fun ChessAiHome(onLaunchCoach: () -> Unit) {
    MaterialTheme(colorScheme = darkColorScheme(
        background = Bg, surface = Panel, primary = Accent,
        onBackground = Color.White, onSurface = Color.White
    )) {
        Surface(modifier = Modifier.fillMaxSize(), color = Bg) {
            Column(
                modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("CHESS AI", color = Accent, fontSize = 12.sp, fontWeight = FontWeight.Bold, letterSpacing = 2.sp)
                        Text("Live Coach", color = Color.White, fontSize = 29.sp, fontWeight = FontWeight.Bold)
                    }
                    Surface(color = Color(0xFF203021), shape = RoundedCornerShape(50)) {
                        Text("●  ГОТОВ", color = Accent, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 11.sp, fontWeight = FontWeight.Bold)
                    }
                }
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(24.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Visibility, null, tint = Accent)
                            Spacer(Modifier.width(8.dp))
                            Text("ПРЕДПРОСМОТР ДОСКИ", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        }
                        ChessBoardPreview()
                        Text("Демонстрационная позиция интерфейса", color = Muted, fontSize = 11.sp)
                    }
                }
                Card(colors = CardDefaults.cardColors(containerColor = Panel), shape = RoundedCornerShape(20.dp)) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("ЛУЧШИЙ ХОД", color = Muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("Nf3", color = Accent, fontSize = 30.sp, fontWeight = FontWeight.Bold)
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text("Конь g1 → f3", color = Color.White, fontWeight = FontWeight.SemiBold)
                                Text("Ожидание подключения анализа", color = Muted, fontSize = 12.sp)
                            }
                        }
                    }
                }
                Spacer(Modifier.weight(1f))
                Button(
                    onClick = onLaunchCoach,
                    modifier = Modifier.fillMaxWidth().height(56.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF10170B))
                ) {
                    Icon(Icons.Default.Bolt, null)
                    Spacer(Modifier.width(8.dp))
                    Text("ЗАПУСТИТЬ ПЛАВАЮЩИЙ COACH", fontWeight = FontWeight.Bold)
                }
                Text("Этап 2 · Плавающая панель · демо-позиция", color = Muted, fontSize = 11.sp, modifier = Modifier.align(Alignment.CenterHorizontally))
            }
        }
    }
}

@Composable
private fun ChessBoardPreview() {
    val rows = listOf(
        listOf("♜","♞","♝","♛","♚","♝","♞","♜"),
        listOf("♟","♟","♟","♟","♟","♟","♟","♟"),
        listOf("","","","","","","",""),
        listOf("","","","","","","",""),
        listOf("","","","","","","",""),
        listOf("","","","","","","",""),
        listOf("♙","♙","♙","♙","♙","♙","♙","♙"),
        listOf("♖","♘","♗","♕","♔","♗","♘","♖")
    )
    Column(Modifier.fillMaxWidth().aspectRatio(1f)) {
        rows.forEachIndexed { r, row ->
            Row(Modifier.weight(1f)) {
                row.forEachIndexed { c, piece ->
                    val highlighted = (r == 7 && c == 6) || (r == 5 && c == 5)
                    Box(
                        Modifier.weight(1f).fillMaxHeight()
                            .background(if (highlighted) Accent else if ((r + c) % 2 == 0) LightSquare else DarkSquare),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(piece, fontSize = 27.sp, color = if (piece in listOf("♙","♖","♘","♗","♕","♔")) Color.White else Color(0xFF18211D))
                    }
                }
            }
        }
    }
}
