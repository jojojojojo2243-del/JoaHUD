package com.joassam.hud2

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.util.Base64
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.security.MessageDigest

/** 설정 화면: 위에서부터 차례로 하면 됨 */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var box: LinearLayout
    private lateinit var keys: TextView
    private lateinit var perms: TextView
    private lateinit var model: TextView
    private lateinit var update: TextView
    private lateinit var fav: EditText
    private var shown = ""
    private lateinit var light: TextView
    private lateinit var favCount: TextView
    private val tick = object : Runnable { override fun run() { refresh(); box.postDelayed(this, 1000) } }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        prefs = Prefs(this)
        box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(40, 90, 40, 90) }
        setContentView(ScrollView(this).apply { addView(box) })
        text("조아 HUD", 28f, HudView.GREEN)
        text("위에서부터 차례로 해 주세요. 티맵은 꺼 주세요. '조아 HUD 시험' 앱이 깔려 있으면 지워 주세요.", 16f)

        head("1. 카카오에 이 앱 등록")
        text("카카오 앱 관리 페이지 > 앱 > 플랫폼 키 > 네이티브 앱 키에 아래 두 값을 넣어 주세요.", 15f)
        text("패키지 이름: $packageName\n키 해시: ${keyHash()}", 15f, Color.WHITE)
        button("패키지 이름 복사") { copy(packageName) }
        button("키 해시 복사") { copy(keyHash()) }

        head("2. 카카오 키 넣기")
        val native = field("네이티브 앱 키", prefs.nativeKey, true)
        val rest = field("REST API 키", prefs.restKey, true)
        button("키 저장") {
            prefs.nativeKey = native.text.toString(); prefs.restKey = rest.text.toString()
            toast("이 폰의 앱 안에만 저장했습니다"); refresh()
        }
        keys = text("", 15f)

        text("자유 대화 (안 넣어도 다른 기능은 모두 됨)\n구글 제미나이 무료 키를 넣고 \"하이 조아, 대화하자\"라고 하면 이야기를 나눌 수 있습니다. 하신 말의 글자가 구글로 가고, 무료 키는 구글이 그 내용을 제품 개선에 쓰며 사람이 볼 수도 있습니다. 위치, 목적지, 자주 가는 곳은 앱이 보내지 않습니다. 이름, 주소, 비밀번호는 말하지 마세요. 만 18세 이상만 쓸 수 있습니다. 키에 결제 수단을 연결하지 않으면 요금이 나오지 않습니다.", 15f)
        val gemini = field("제미나이 키", prefs.geminiKey, true)
        button("제미나이 키 저장") { prefs.geminiKey = gemini.text.toString(); toast(if (prefs.geminiKey.isEmpty()) "제미나이 키를 지웠습니다" else "이 폰의 앱 안에만 저장했습니다"); refresh() }
        button("제미나이 무료 키 받는 곳 열기") { open(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey"))) }

        head("3. 권한 허용")
        perms = text("", 15f)
        button("위치, 마이크, 알림 허용") {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.RECORD_AUDIO) +
                if (android.os.Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.POST_NOTIFICATIONS) else arrayOf(), 1)
        }
        button("다른 앱 위에 표시 허용 (시동 걸 때 화면 띄우기)") {
            open(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }

        head("4. 음성 자료 받기")
        text("약 239MB라서 와이파이에서 받아 주세요. 처음 한 번만 받습니다.", 15f)
        model = text("", 15f)
        button("음성 자료 받기") { EarModel.fetch(this); refresh() }

        head("5. 자주 가는 곳 (선택)")
        text("저장한 이름을 말하면 그 주소로 안내합니다. 한 줄에 하나씩 \"집=주소\"처럼 적거나 엑셀로 불러오세요. 이 폰에만 저장합니다.", 15f)
        favCount = text("", 15f)
        shown = prefs.favorites
        fav = field("집=주소", prefs.favorites, false).apply {
            maxLines = 10
            setOnTouchListener { v, _ -> v.parent.requestDisallowInterceptTouchEvent(v.canScrollVertically(1) || v.canScrollVertically(-1)); false }
        }
        button("자주 가는 곳 저장") { prefs.favorites = fav.text.toString(); shown = fav.text.toString(); refresh(); toast("${Favs.parse(prefs.favorites).size}곳을 저장했습니다") }
        button("엑셀 파일로 불러오기 (A열 이름, B열 주소)") {
            runCatching {
                @Suppress("DEPRECATION")
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), PICK)
            }.onFailure { toast("파일 고르는 화면을 열지 못했습니다") }
        }

        head("6. 시작")
        check("유리에 비추도록 좌우 뒤집기", prefs.mirror) { prefs.mirror = it }
        check("시동에 맞춰 켜고 끄기 (충전 시작과 끝)", prefs.ignition) {
            prefs.ignition = it
            if (it && !Settings.canDrawOverlays(this)) toast("3번에서 '다른 앱 위에 표시'도 허용해 주세요")
            DriveService.send(this, null)
        }
        fun ink() = "운전 화면 글씨 색: ${HudView.COLORS[prefs.color.coerceIn(0, HudView.COLORS.lastIndex)].name} (누르면 바뀜)"
        button(ink()) {
            val n = (prefs.color + 1) % HudView.COLORS.size
            if (DriveService.driving) DriveService.live?.color(n) else prefs.color = n
            (it as Button).text = ink()
        }
        light = text("", 15f)
        button("폰의 화면 설정 열기") { open(Intent(Settings.ACTION_DISPLAY_SETTINGS)) }
        button("운전 화면 열기") { HudActivity.open(this) }
        val q = field("글자로 목적지 찾아보기", "", false).apply { inputType = InputType.TYPE_CLASS_TEXT }
        button("이 목적지로 시험") { if (q.text.isBlank()) toast("목적지를 적어 주세요") else HudActivity.open(this, q.text.toString().trim()) }

        head("말로 하는 명령")
        text("먼저 \"하이 조아\"라고 부르고, \"네?\" 하면 바로 이어서 말씀하세요.\n\n$COMMANDS", 16f, Color.WHITE)

        head("7. 업데이트")
        text("새 버전은 운전 중에 받아 두고, 운전이 끝나면 설치합니다. 처음 한 번 설치 허용이 필요합니다. 버전마다 약 63MB를 씁니다.", 15f)
        update = text("", 15f)
        button("이 앱의 설치 허용") { open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))) }
        button("지금 업데이트") {
            val a = Update.ask
            when {
                a != null -> { Update.ask = null; open(a) }
                !packageManager.canRequestPackageInstalls() -> toast("먼저 '이 앱의 설치 허용'을 켜 주세요")
                DriveService.driving -> { Update.check(this); toast("지금은 운전 중으로 되어 있어 받기만 합니다. '모두 끄기'를 하거나 시동을 끄면 설치합니다") }
                else -> Update.check(this) { if (it) Update.install(this, false) }
            }
            refresh()
        }

        head("기록과 정보")
        button("기록 보기") {
            AlertDialog.Builder(this).setTitle("기록").setMessage(Log2.text()).setPositiveButton("닫기", null)
                .setNeutralButton("복사") { _, _ -> copy(Log2.text()) }.show()
        }
        button("사용한 오픈소스") {
            AlertDialog.Builder(this).setTitle("사용한 오픈소스").setMessage(LICENSES).setPositiveButton("닫기", null).show()
        }
        text("밖으로 나가는 것: 위치와 목적지가 카카오로 갑니다. 말소리는 폰 안에서만 처리하고 저장하지 않습니다. 앱 기록은 이 폰 안에만 남기며, 들은 말과 장소 이름은 앱이 꺼지면 사라집니다.", 14f)
        text("버전 ${BuildConfig.VERSION_NAME}", 13f)
        if (prefs.ignition) DriveService.send(this, null)
        if (!DriveService.driving) Update.check(this)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(req: Int, res: Int, data: Intent?) {
        val u = data?.data
        if (req != PICK || res != RESULT_OK || u == null) return
        Thread {
            val r = runCatching {
                val b = contentResolver.openInputStream(u)!!.use { it.readBytes() }
                FavImport.parse(b, "").map { Fav(it[0], it[1]) }
            }
            runOnUiThread { r.onSuccess(::take).onFailure { toast("불러오지 못했습니다. 엑셀(.xlsx) 파일인지 확인해 주세요\n원문: ${it.message ?: it.javaClass.simpleName}") } }
        }.start()
    }

    /** 불러온 목록을 지금 목록에 더해 저장 */
    internal fun take(l: List<Fav>) {
        if (l.isEmpty()) { toast("읽은 곳이 없습니다. A열이 이름, B열이 주소인지 확인해 주세요"); return }
        prefs.favorites = Favs.merge(fav.text.toString(), l)
        fav.setText(prefs.favorites); shown = prefs.favorites; refresh()
        toast("엑셀에서 ${l.size}곳을 불러왔습니다. 같은 이름은 새 주소로 바꿨습니다")
    }

    override fun onResume() {
        super.onResume()
        light.text = if (Daylight.auto(this)) "햇빛에서 더 밝게: 쓸 수 있음 (폰의 자동 밝기가 켜져 있음)"
            else "햇빛에서 더 밝게: 못 씀. 아래에서 '밝기 최적화'(자동 밝기)를 켜면 햇빛이 강할 때 폰이 화면을 더 밝게 할 수 있습니다. 다른 앱에서는 밝기가 저절로 바뀝니다."
        // 운전 중 말로 등록한 곳이 옛 글로 덮이지 않게, 손대지 않았으면 새 목록을 보여 줌
        if (fav.text.toString() == shown && shown != prefs.favorites) { shown = prefs.favorites; fav.setText(shown) }
        tick.run()
    }
    override fun onPause() { box.removeCallbacks(tick); super.onPause() }

    private fun has(p: String) = checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun mark(ok: Boolean, t: String) = (if (ok) "✓ " else "✗ ") + t

    private fun refresh() {
        keys.text = mark(prefs.nativeKey.isNotEmpty(), "네이티브 앱 키") + "\n" + mark(prefs.restKey.isNotEmpty(), "REST API 키") + "\n" + (if (prefs.geminiKey.isNotEmpty()) "✓ 제미나이 키" else "제미나이 키 없음 (자유 대화만 안 됨)")
        val n = Favs.parse(prefs.favorites).size
        favCount.text = if (n > 0) "✓ ${n}곳 저장되어 있습니다" else "아직 저장한 곳이 없습니다"
        perms.text = listOf(mark(has(Manifest.permission.ACCESS_FINE_LOCATION), "위치"), mark(has(Manifest.permission.RECORD_AUDIO), "마이크"),
            mark(Settings.canDrawOverlays(this), "다른 앱 위에 표시")).joinToString("\n")
        update.text = mark(packageManager.canRequestPackageInstalls(), "설치 허용") + "\n지금 버전 ${BuildConfig.VERSION_CODE}. ${Update.status}" +
            if (DriveService.driving) "\n운전 중에는 새 버전을 받기만 하고, 시동을 끄거나 '모두 끄기'를 하면 설치합니다" else ""
        model.text = if (EarModel.ready(this)) "✓ 받아 두었습니다" else EarModel.status.ifEmpty { if (EarModel.busy) "받는 중" else "✗ 아직 받지 않았습니다" }
    }

    @SuppressLint("PackageManagerGetSignatures")
    private fun keyHash(): String {
        // 카카오 부품과 같은 방법으로 읽음. 서명을 바꾼 앱에서는 첫 서명의 값이 나오고, 카카오도 그 값을 봄
        @Suppress("DEPRECATION") val s = packageManager.getPackageInfo(packageName, PackageManager.GET_SIGNATURES).signatures?.firstOrNull() ?: return "확인하지 못함"
        return Base64.encodeToString(MessageDigest.getInstance("SHA-1").digest(s.toByteArray()), Base64.NO_WRAP)
    }

    private fun copy(s: String) { getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("조아 HUD", s)); toast("복사했습니다") }
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    private fun open(i: Intent) { runCatching { startActivity(i) }.onFailure { toast("설정 화면을 열지 못했습니다") } }

    private fun head(s: String) = text("\n$s", 20f, HudView.GREEN)
    private fun text(s: String, size: Float, color: Int = Color.LTGRAY) = TextView(this).apply { text = s; textSize = size; setTextColor(color); setPadding(0, 8, 0, 8); box.addView(this) }
    private fun button(s: String, f: (View) -> Unit) = Button(this).apply { text = s; textSize = 17f; isAllCaps = false; setOnClickListener(f); box.addView(this) }
    private fun check(s: String, v: Boolean, f: (Boolean) -> Unit) = CheckBox(this).apply { text = s; textSize = 16f; isChecked = v; setPadding(8, 20, 0, 20); setOnCheckedChangeListener { _, x -> f(x) }; box.addView(this) }
    private fun field(h: String, v: String, secret: Boolean) = EditText(this).apply {
        hint = h; setText(v); textSize = 16f
        inputType = if (secret) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
        box.addView(this)
    }

    companion object {
        private const val PICK = 7
        const val COMMANDS = "목적지: 대전역 가자, 집, 본가\n들를 곳: 주유소 들렀다 가자\n길 종류: 빠른 길로, 짧은 길로, 무료 도로로, 고속도로로, 추천 길로\n고르기: 1번, 2번, 3번 또는 이름 (읽는 도중에는 첫 번째, 두 번째)\n다른 후보: 다음\n다시 듣기: 다시 읽어 줘\n다시 말하기: 다시\n잘못 갔을 때: 아니, 거기 말고\n그만두기: 취소\n자주 가는 곳 등록: 여기 저장해, 목적지 저장해, 세종시청 저장해\n지도: 지도 보여줘, 지도 꺼, 지도 크게, 지도 작게\n묻기: 버전 몇이야, 업데이트 됐어, 뭐가 바뀌었어, 몇 시에 도착해, 다음에 어디서 돌아, 앞에 단속 있어, 지금 잘 되고 있어, 배터리 얼마나 남았어\n이야기: 대화하자 (끝낼 때는 그만)\n길안내 끝: 안내 종료\n남은 거리와 시간: 얼마나 남았어\n소리: 소리 크게, 소리 작게, 소리 최대\n글씨: 글씨 크게, 글씨 작게, 글씨 최대, 글씨 보통\n글씨 색: 글씨 녹색, 글씨 노란색, 글씨 하늘색, 글씨 하얀색\n밝기: 화면 밝게, 화면 어둡게, 밝기 최대\n거울 보기: 좌우 뒤집기\n끄기: 모두 꺼\n명령 듣기: 도움말"
        const val LICENSES = "sherpa-onnx (k2-fsa, Apache-2.0)\nONNX Runtime (Microsoft, MIT)\nSilero VAD (MIT)\nSenseVoiceSmall (Alibaba FunASR, FunASR Model License 1.1)\n카카오내비 길찾기 SDK (카카오모빌리티)"
    }
}
