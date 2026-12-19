package deathclip;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.combo_options.AudioCodec;
import com.moulberry.flashback.combo_options.ExportProjection;
import com.moulberry.flashback.combo_options.VideoCodec;
import com.moulberry.flashback.combo_options.VideoContainer;
import com.moulberry.flashback.exporting.ExportJob;
import com.moulberry.flashback.exporting.ExportSettings;
import com.moulberry.flashback.keyframe.impl.CameraKeyframe;
import com.moulberry.flashback.keyframe.impl.TickrateKeyframe;
import com.moulberry.flashback.keyframe.interpolation.InterpolationType;
import com.moulberry.flashback.keyframe.types.CameraKeyframeType;
import com.moulberry.flashback.keyframe.types.SpeedKeyframeType;
import com.moulberry.flashback.playback.ReplayServer;
import com.moulberry.flashback.state.EditorScene;
import com.moulberry.flashback.state.EditorState;
import com.moulberry.flashback.state.EditorStateManager;
import com.moulberry.flashback.state.KeyframeTrack;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.UUID;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.minecraft.client.CloudStatus;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.fog.FogData;
import net.minecraft.world.phys.Vec3;
import org.bytedeco.ffmpeg.avcodec.AVPacket;
import org.bytedeco.ffmpeg.global.avutil;
import org.bytedeco.javacv.FFmpegFrameGrabber;
import org.bytedeco.javacv.FFmpegFrameRecorder;
import org.joml.Vector3d;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 常駐プログラム（watcher）が -Ddeathclip.job=<ジョブの JSON> を付けて起動したときだけ動く。
// リプレイを開き、死んだプレイヤーの視点（1 人称、ホットバー付き）で動画に書き出し、結果を書いてゲームを終了する。
// ジョブに ascent があれば、続けて「リス地点から真下を見下ろしながら上空へ昇っていく」カットも書き出し、1 本につなぐ。
// 付けずに起動したときは何もしない。
public final class DeathClipRenderer implements ClientModInitializer {
    private static final Logger LOGGER = LoggerFactory.getLogger("DeathClipRenderer");
    // この時間を過ぎたら諦めて終了する（ゲームが固まって残り続けないように）
    private static final long TIMEOUT_MILLIS = 20 * 60 * 1000L;

    private enum Stage { WAIT_TITLE, WAIT_REPLAY, WAIT_WORLD, EXPORTING, EXPORTING_CAMERA, DONE }
    // 昇天→潜行カット：リス地点のまわりを大きく回りながら斜め上から見下ろして上空へ昇り、
    // 上空で一瞬止まってから、そのまま拠点を通り抜けて地下へ潜り、拠点を見上げながら奈落まで落ちる（1 カット）
    private static final double FLIGHT_START_RADIUS = 3.0;
    // 上空での半径（描画距離に対する割合）
    private static final double FLIGHT_TOP_RADIUS_RATIO = 0.12;
    // 潜るときは、この半径まで寄ってから地下へ入る（真上・真下を向くと向きが決まらないので 0 にはしない。
    // 小さいほど、地面を抜けるときに見下ろし→見上げの切り替わりが急になる）
    private static final double FLIGHT_DIVE_RADIUS = 18.0;
    private static final double FLIGHT_START_HEIGHT = 2.0;
    // 上空の高さ：地表が描画距離の限界（霧）に消えかけるぐらいまで昇る（描画距離に対する割合）
    private static final double FLIGHT_TOP_HEIGHT_RATIO = 0.8;
    // オーバーワールドの底の高さ。リス地点は必ずオーバーワールドにある
    // （ネザーで死ぬと、この時点で開いているのはネザーなので、そのワールドの底を使うと途中で止まってしまう）
    private static final double OVERWORLD_BOTTOM = -64.0;
    // 奈落の深さ：岩盤が描画距離の限界に消えかけるぐらい、ワールドの底より下まで潜る（描画距離に対する割合）
    private static final double FLIGHT_BELOW_BOTTOM_RATIO = 0.92;
    // 全体で回る量（周）
    private static final double FLIGHT_TURNS = 1.75;
    // 昇る区間・上空で止まる区間の終わり（全体を 0〜1 として）
    private static final double FLIGHT_UP_END = 0.38;
    private static final double FLIGHT_TOP_END = 0.41;
    // 潜る途中、拠点を通り抜けるところ（全体を 0〜1 として）と、そのときの高さ（リス地点から）・落ちる速さ（ブロック/秒）。
    // ここを全速で抜けると、見下ろし→見上げの切り替わりが一瞬になって目が回るので、少しゆるめてから奈落へ加速する
    private static final double FLIGHT_CROSS = 0.62;
    private static final double FLIGHT_CROSS_HEIGHT = -6.0;
    private static final double FLIGHT_CROSS_SPEED = 45.0;
    // 録画に入っている地形の、リス地点から端までのおおよその距離（サーバーの view-distance 10 = 160 ブロックより少し内側）。
    // 昇天→潜行カットでは、四角く切れた端が見えないよう、ここが霧に消えるようにする
    private static final double RECORDED_RADIUS = 150.0;
    // 霧が濃くなり始める距離（消えきる距離に対する割合）
    private static final double FOG_START_RATIO = 0.75;
    // キーフレームを置く間隔（ティック）。間は Flashback がなめらかにつなぐ
    private static final int KEYFRAME_STEP = 4;
    // 死んですぐ抜けた人の録画は GAME OVER がほとんど映らずに終わる。死亡後の映像がこのティック数より短ければ、
    // 最後の画面をこの秒数だけ止めてから昇天カットに移る
    private static final int HOLD_IF_SHORTER_TICKS = 40;
    private static final float HOLD_SECONDS = 2.5f;

    private Job job;
    private Path jobFile;
    // 書き出したカット（順につなぐ）と、これから書き出すカメラのカット
    private final java.util.List<Path> cuts = new java.util.ArrayList<>();
    private final java.util.ArrayDeque<String> cameraCuts = new java.util.ArrayDeque<>();
    private Stage stage = Stage.WAIT_TITLE;
    private int stageTicks;
    private long startedAt;
    // 視点を付ける相手（ジョブなしで起動したときは null。ReplayServerSpectateMixin が使う）
    private static volatile UUID target;
    // true のあいだは観戦をやめさせる（昇天カットではカメラのキーフレームで動かすため）
    private static volatile boolean releaseCamera;
    // ジョブを渡されて動いているか
    private static volatile boolean active;

    // ジョブを渡されて動いているか（BedrockFloorMixin が使う）
    public static boolean active() {
        return active;
    }

    // 昇天→潜行カットの霧。カットを撮っていないあいだは null
    private static volatile FlightFog flightFog;
    // 昇天→潜行カットの前の雲の設定
    private CloudStatus clouds;

    // 上空から見下ろしているあいだは、太陽と月を描かない（地平線の下にあるものが、地形の端の外に見えてしまうため）
    private static volatile boolean hideSunAndMoon;

    public static boolean hideSunAndMoon() {
        return hideSunAndMoon;
    }

    private record FlightFog(double x, double y, double z, double reach) {
    }

    // 昇天→潜行カットのあいだ、霧を「録画に入っている地形の端がちょうど消える」距離に合わせる（FogMixin が使う）。
    // 高く昇る（深く潜る）ほど遠くまで見えるが、描画距離より先は見えないので、最後は地表（岩盤）も霧に消えていく
    public static void adjustFog(FogData fog, Vec3 camera, float pitch) {
        FlightFog flight = flightFog;
        hideSunAndMoon = flight != null && pitch > 35.0f;
        if (flight == null) {
            return;
        }
        // 地形までの縦の距離（地下にいるあいだは 0）
        double below = Math.max(0.0, OVERWORLD_BOTTOM - camera.y);
        double vertical = Math.max(below, camera.y - flight.y);
        double edge = Math.max(64.0, RECORDED_RADIUS - Math.hypot(camera.x - flight.x, camera.z - flight.z));
        double end = Math.min(flight.reach, Math.hypot(Math.max(0.0, vertical), edge));
        fog.environmentalStart = (float) (end * FOG_START_RATIO);
        fog.environmentalEnd = (float) end;
        // 奈落では霧が真っ黒になるので、空も同じ色にして、消えた地形の影が空に残らないようにする
        fog.skyEnd = (float) (fog.skyEnd * Math.max(0.0, 1.0 - below / 64.0) + 0.01);
    }

    public static UUID target() {
        return target;
    }

    // ジョブ付きで起動しているか
    public static boolean hasJob() {
        return target != null || releaseCamera;
    }

    public static boolean releaseCamera() {
        return releaseCamera;
    }

    @Override
    public void onInitializeClient() {
        String jobPath = System.getProperty("deathclip.job");
        if (jobPath == null || jobPath.isBlank()) {
            return;
        }
        jobFile = Path.of(jobPath);
        try {
            job = Job.read(jobFile);
        } catch (IOException | RuntimeException e) {
            LOGGER.error("Could not read the job {}", jobFile, e);
            return;
        }
        startedAt = System.currentTimeMillis();
        active = true;
        target = job.target;
        LOGGER.info("Rendering {} ticks {}-{} of {} to {}", job.target, job.startTick, job.endTick, job.replay, job.output);
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
    }

    private void tick(Minecraft minecraft) {
        if (stage == Stage.DONE) {
            return;
        }
        stageTicks++;
        try {
            if (System.currentTimeMillis() - startedAt > TIMEOUT_MILLIS) {
                finish(minecraft, false, "timed out at stage " + stage);
                return;
            }
            switch (stage) {
                case WAIT_TITLE -> waitTitle(minecraft);
                case WAIT_REPLAY -> waitReplay(minecraft);
                case WAIT_WORLD -> waitWorld(minecraft);
                case EXPORTING -> waitExport(minecraft);
                case EXPORTING_CAMERA -> waitCameraCut(minecraft);
                default -> {
                }
            }
        } catch (Throwable t) {
            LOGGER.error("Rendering failed", t);
            finish(minecraft, false, t.toString());
        }
    }

    // タイトル画面（または最初の案内画面）が出て、読み込みが終わったらリプレイを開く
    private void waitTitle(Minecraft minecraft) {
        if (minecraft.gui.overlay() != null || minecraft.level != null || minecraft.gui.screen() == null || stageTicks < 40) {
            return;
        }
        LOGGER.info("Opening the replay");
        next(Stage.WAIT_REPLAY);
        Flashback.openReplayWorld(job.replay);
    }

    // リプレイのサーバーとプレイヤーができるのを待つ
    private void waitReplay(Minecraft minecraft) {
        if (!Flashback.isInReplay() || Flashback.getReplayServer() == null || minecraft.player == null
                || EditorStateManager.getCurrent() == null) {
            if (stageTicks > 20 * 120) {
                throw new IllegalStateException("the replay did not open within 2 minutes");
            }
            return;
        }
        next(Stage.WAIT_WORLD);
    }

    // チャンクの読み込みを少し待ってから、カメラを置いて書き出しを始める
    private void waitWorld(Minecraft minecraft) throws IOException {
        if (stageTicks < 60) {
            return;
        }
        ReplayServer server = Flashback.getReplayServer();
        int total = server.getTotalReplayTicks();
        int start = Math.max(0, Math.min(job.startTick, total));
        int end = Math.max(start + 1, Math.min(job.endTick, total));

        EditorState editorState = EditorStateManager.getCurrent();
        long stamp = editorState.acquireWrite();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);
            // カメラのキーフレームは置かない（視点は死んだプレイヤーに付けたまま）
            scene.keyframeTracks.clear();
            if (job.ascent != null && job.deathTick >= 0 && total - job.deathTick < HOLD_IF_SHORTER_TICKS && end - start > 1) {
                // 最後の 1 ティックを HOLD_SECONDS 秒かけて再生する（ほぼ静止画になる）。
                // コマの刻み（30fps なら 2/3 ティック）の都合で途中から入るので、残りの分で速さを決める
                double step = 20.0 / job.fps;
                int before = end - 1 - start;
                double remaining = 1.0 - (Math.ceil(before / step - 1e-6) * step - before);
                KeyframeTrack speed = new KeyframeTrack(SpeedKeyframeType.INSTANCE);
                speed.keyframesByTick.put(end - 1, new TickrateKeyframe((float) (remaining / HOLD_SECONDS), InterpolationType.HOLD));
                scene.keyframeTracks.add(speed);
                LOGGER.info("The replay ends {} ticks after the death: holding the last picture", total - job.deathTick);
            }
            // 音は死んだプレイヤーの位置で聞こえるようにする
            editorState.audioSourceEntity = job.target;
            // 洞窟や夜でも何が起きたか見えるように暗視にする
            editorState.replayVisuals.overrideNightVision = true;
            // 画面の表示：ホットバーとタイトル（GAME OVER）とアクションバーは出し、チャットなどは出さない
            editorState.replayVisuals.showHotbar = true;
            editorState.replayVisuals.showTitleText = true;
            editorState.replayVisuals.showActionBar = true;
            editorState.replayVisuals.showChat = false;
            editorState.replayVisuals.showBossBar = false;
            editorState.replayVisuals.showScoreboard = false;
        } finally {
            editorState.release(stamp);
        }
        editorState.markDirty();

        Files.createDirectories(job.output.toAbsolutePath().getParent());
        Files.deleteIfExists(job.output);
        Files.deleteIfExists(firstCut());
        Files.deleteIfExists(cutFile("flight"));
        Vec3 position = minecraft.player.position();
        ExportSettings settings = new ExportSettings("deathclip", editorState.copy(),
                position, minecraft.player.getYRot(), minecraft.player.getXRot(),
                job.width, job.height, start, end,
                ExportProjection.PERSPECTIVE, 1.0f,
                job.fps, true, false,
                VideoContainer.MP4, VideoCodec.H264, pickEncoder(), job.bitrate, false, false, false,
                true, job.audio ? AudioCodec.AAC : null,
                job.ascent != null ? firstCut() : job.output, null);
        LOGGER.info("Starting the export of ticks {}-{} (replay has {})", start, end, total);
        next(Stage.EXPORTING);
        Flashback.EXPORT_JOB = new ExportJob(settings);
    }

    // 書き出しはゲームの1フレームの中で最後まで進むので、終わったら次へ進む
    private void waitExport(Minecraft minecraft) {
        if (Flashback.EXPORT_JOB != null) {
            return;
        }
        if (job.ascent == null) {
            if (Files.isRegularFile(job.output) && size(job.output) > 0) {
                finish(minecraft, true, null);
            } else {
                finish(minecraft, false, "the export finished without writing " + job.output);
            }
            return;
        }
        if (!Files.isRegularFile(firstCut()) || size(firstCut()) == 0) {
            finish(minecraft, false, "the export finished without writing " + firstCut());
            return;
        }
        cuts.add(firstCut());
        cameraCuts.add("flight");
        nextCameraCut(minecraft);
    }

    // 次のカメラのカットを始める。残りがなければつないで終わる
    private void nextCameraCut(Minecraft minecraft) {
        while (!cameraCuts.isEmpty()) {
            String name = cameraCuts.poll();
            try {
                startCameraCut(minecraft, name);
                return;
            } catch (Throwable t) {
                // 作れないカットは飛ばして、できたものだけで投稿する
                LOGGER.error("Could not start the {} cut; skipping it", name, t);
            }
        }
        joinAndFinish(minecraft);
    }

    // カメラのカット：リス地点の近くにいた頃のリプレイで、キーフレームで動くカメラで撮る
    // flight: 斜め上から見下ろして回りながら上空へ昇り、そのまま地下を通り抜けて奈落まで潜る
    private void startCameraCut(Minecraft minecraft, String name) {
        ReplayServer server = Flashback.getReplayServer();
        int total = server.getTotalReplayTicks();
        Ascent ascent = job.ascent;
        int start = Math.max(0, Math.min(ascent.startTick, total - ascent.ticks));
        int end = Math.min(total, start + ascent.ticks);
        if (end - start < 20) {
            throw new IllegalStateException("the replay is too short for the " + name + " cut");
        }
        double x = ascent.x + 0.5;
        double z = ascent.z + 0.5;
        double y = ascent.y;

        // 描画距離（ブロック）
        double reach = minecraft.options.renderDistance().get() * 16.0;
        KeyframeTrack camera = new KeyframeTrack(CameraKeyframeType.INSTANCE);
        CameraKeyframe first = null;
        for (int tick = start; ; tick = Math.min(end, tick + KEYFRAME_STEP)) {
            double u = (tick - start) / (double) (end - start);
            CameraKeyframe keyframe = flight(x, y, z, reach, (end - start) / 20.0, u);
            if (first == null) {
                first = keyframe;
            }
            camera.keyframesByTick.put(tick, keyframe);
            if (tick == end) {
                break;
            }
        }

        EditorState editorState = EditorStateManager.getCurrent();
        long stamp = editorState.acquireWrite();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);
            scene.keyframeTracks.clear();
            scene.keyframeTracks.add(camera);
            // 死んだ本人は映さない（過去の町に本人が歩いていると変なので）
            editorState.hideDuringExport.add(job.target);
            // 音はカメラの位置で聞く
            editorState.audioSourceEntity = null;
            editorState.replayVisuals.showTitleText = false;
            editorState.replayVisuals.showActionBar = false;
        } finally {
            editorState.release(stamp);
        }
        editorState.markDirty();

        // 霧をカメラに合わせて動かす（FogMixin が見る）。雲は拠点を隠すので出さない（終わったら戻す）
        flightFog = new FlightFog(x, y, z, reach);
        clouds = minecraft.options.cloudStatus().get();
        minecraft.options.cloudStatus().set(CloudStatus.OFF);

        // 観戦をやめさせる（ReplayServerSpectateMixin が見る）
        target = null;
        releaseCamera = true;
        // 地下や奈落からでも、スペクテイターのように洞窟や拠点が透けて見えるようにする
        // （切らないと、カメラが地面の中や世界の外にあるとき、隠れていると判断された部分が描かれない）
        minecraft.smartCull = false;

        Path file = cutFile(name);
        ExportSettings settings = new ExportSettings("deathclip-" + name, editorState.copy(),
                new Vec3(first.position.x, first.position.y, first.position.z), first.yaw, first.pitch,
                job.width, job.height, start, end,
                ExportProjection.PERSPECTIVE, 1.0f,
                job.fps, true, false,
                // ホットバーなどの画面表示は出さない（noGui）
                VideoContainer.MP4, VideoCodec.H264, pickEncoder(), job.bitrate, false, false, true,
                true, job.audio ? AudioCodec.AAC : null,
                file, null);
        LOGGER.info("Starting the {} cut at {} {} {}, ticks {}-{}", name, ascent.x, ascent.y, ascent.z, start, end);
        currentCut = file;
        next(Stage.EXPORTING_CAMERA);
        Flashback.EXPORT_JOB = new ExportJob(settings);
    }

    private Path currentCut;

    private void waitCameraCut(Minecraft minecraft) {
        if (Flashback.EXPORT_JOB != null) {
            return;
        }
        if (Files.isRegularFile(currentCut) && size(currentCut) > 0) {
            cuts.add(currentCut);
        } else {
            LOGGER.error("The cut {} was not written; skipping it", currentCut);
        }
        nextCameraCut(minecraft);
    }

    private void joinAndFinish(Minecraft minecraft) {
        if (cuts.size() > 1) {
            try {
                concat(cuts, job.output);
                for (Path cut : cuts) {
                    Files.deleteIfExists(cut);
                }
                finish(minecraft, true, null);
                return;
            } catch (Throwable t) {
                LOGGER.error("Could not join the cuts; posting the first cut only", t);
            }
        }
        useFirstCutOnly(minecraft);
    }

    private void useFirstCutOnly(Minecraft minecraft) {
        try {
            Files.move(firstCut(), job.output, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(cutFile("flight"));
            finish(minecraft, true, null);
        } catch (IOException e) {
            finish(minecraft, false, "could not move " + firstCut() + ": " + e);
        }
    }

    // 同じ設定で書き出したカットを、再エンコードせずにつなぐ（ffmpeg の concat と同じ）
    private static void concat(java.util.List<Path> parts, Path output) throws Exception {
        Path list = output.resolveSibling(output.getFileName() + ".concat.txt");
        StringBuilder text = new StringBuilder();
        for (Path part : parts) {
            text.append("file '").append(escape(part)).append("'\n");
        }
        Files.writeString(list, text.toString(), StandardCharsets.UTF_8);
        Files.deleteIfExists(output);
        try (FFmpegFrameGrabber grabber = new FFmpegFrameGrabber(list.toFile())) {
            grabber.setFormat("concat");
            grabber.setOption("safe", "0");
            grabber.start();
            try (FFmpegFrameRecorder recorder = new FFmpegFrameRecorder(output.toFile(),
                    grabber.getImageWidth(), grabber.getImageHeight(), grabber.getAudioChannels())) {
                recorder.setFormat("mp4");
                recorder.start(grabber.getFormatContext());
                // 音声（AAC）は頭に助走が付くので、2 本目の先頭が 1 本目の末尾と少し重なる。
                // 時刻が戻るパケットは mp4 に書けないので、重なった音声のパケットは捨てる
                long lastAudioDts = Long.MIN_VALUE;
                AVPacket packet;
                while ((packet = grabber.grabPacket()) != null) {
                    int type = grabber.getFormatContext().streams(packet.stream_index()).codecpar().codec_type();
                    if (type == avutil.AVMEDIA_TYPE_AUDIO) {
                        if (packet.dts() <= lastAudioDts) {
                            continue;
                        }
                        lastAudioDts = packet.dts();
                    }
                    recorder.recordPacket(packet);
                }
                recorder.stop();
            }
            grabber.stop();
        } finally {
            Files.deleteIfExists(list);
        }
        if (!Files.isRegularFile(output) || size(output) == 0) {
            throw new IOException("joining wrote nothing to " + output);
        }
    }

    private static String escape(Path file) {
        return file.toAbsolutePath().toString().replace('\\', '/').replace("'", "'\\''");
    }


    private Path firstCut() {
        return job.output.resolveSibling(job.output.getFileName() + ".cut1.mp4");
    }

    private Path cutFile(String name) {
        return job.output.resolveSibling(job.output.getFileName() + "." + name + ".mp4");
    }

    // 昇天→潜行カットのカメラ：u（0〜1）の位置と向き。リス地点 (x, y, z) の少し上をずっと向くので、
    // 上空では見下ろし、地面を抜けると自然に見上げる向きに変わる
    // reach は描画距離（ブロック）。高さと深さはこれに合わせる
    private static CameraKeyframe flight(double x, double y, double z, double reach, double seconds, double u) {
        double topRadius = Math.max(36.0, reach * FLIGHT_TOP_RADIUS_RATIO);
        double topHeight = reach * FLIGHT_TOP_HEIGHT_RATIO;
        double depth = OVERWORLD_BOTTOM - reach * FLIGHT_BELOW_BOTTOM_RATIO - y;
        double r;
        double h;
        if (u <= FLIGHT_UP_END) {
            // ゆっくり浮き上がり、途中で速く、上空でゆっくり止まる
            double e = smooth(u / FLIGHT_UP_END);
            r = FLIGHT_START_RADIUS + (topRadius - FLIGHT_START_RADIUS) * e;
            h = FLIGHT_START_HEIGHT + (topHeight - FLIGHT_START_HEIGHT) * e;
        } else if (u <= FLIGHT_TOP_END) {
            // 上空で町を見せる（回転だけ続く）
            r = topRadius;
            h = topHeight;
        } else {
            // 寄りながら落ち、拠点を少しゆるめの速さで抜けて、奈落へ加速し、底でゆっくり止まる
            double close = smooth(Math.min(1.0, (u - FLIGHT_TOP_END) / (FLIGHT_CROSS - FLIGHT_TOP_END)));
            r = topRadius + (FLIGHT_DIVE_RADIUS - topRadius) * close;
            if (u <= FLIGHT_CROSS) {
                double length = FLIGHT_CROSS - FLIGHT_TOP_END;
                h = hermite(topHeight, FLIGHT_CROSS_HEIGHT, 0.0, -FLIGHT_CROSS_SPEED * length * seconds, (u - FLIGHT_TOP_END) / length);
            } else {
                double length = 1.0 - FLIGHT_CROSS;
                h = hermite(FLIGHT_CROSS_HEIGHT, depth, -FLIGHT_CROSS_SPEED * length * seconds, 0.0, (u - FLIGHT_CROSS) / length);
            }
        }
        // 回転は全体で一続き（止まって見えないよう、一定の速さを混ぜる）
        double angle = Math.toRadians(360.0 * FLIGHT_TURNS * (0.35 * u + 0.65 * smooth(u)));
        Vector3d position = new Vector3d(x + r * Math.cos(angle), y + h, z + r * Math.sin(angle));
        double dx = x - position.x;
        double dy = y + 2.0 - position.y;
        double dz = z - position.z;
        float yaw = (float) Math.toDegrees(Math.atan2(-dx, dz));
        float pitch = (float) -Math.toDegrees(Math.atan2(dy, Math.sqrt(dx * dx + dz * dz)));
        return new CameraKeyframe(position, yaw, pitch, 0.0f, InterpolationType.SMOOTH);
    }

    // 始点・終点と、そこでの傾き（区間全体あたり）を決めてなめらかにつなぐ
    private static double hermite(double from, double to, double fromSlope, double toSlope, double t) {
        double t2 = t * t;
        double t3 = t2 * t;
        return from * (2 * t3 - 3 * t2 + 1) + fromSlope * (t3 - 2 * t2 + t) + to * (3 * t2 - 2 * t3) + toSlope * (t3 - t2);
    }

    private static double smooth(double t) {
        return t * t * (3 - 2 * t);
    }

    // H.264 のソフトウェアエンコーダーがあればそれを使う（ビットレートどおりの大きさになりやすい）
    private static String pickEncoder() {
        String[] encoders = VideoCodec.H264.getEncoders();
        if (encoders == null || encoders.length == 0) {
            return null;
        }
        return Arrays.asList(encoders).contains("libx264") ? "libx264" : encoders[0];
    }

    private void finish(Minecraft minecraft, boolean ok, String error) {
        stage = Stage.DONE;
        flightFog = null;
        if (clouds != null) {
            minecraft.options.cloudStatus().set(clouds);
        }
        JsonObject result = new JsonObject();
        result.addProperty("ok", ok);
        if (ok) {
            result.addProperty("output", job.output.toString());
            result.addProperty("bytes", size(job.output));
        } else {
            result.addProperty("error", error);
        }
        try {
            Files.writeString(job.result, new Gson().toJson(result), StandardCharsets.UTF_8);
        } catch (IOException e) {
            LOGGER.error("Could not write the result {}", job.result, e);
        }
        LOGGER.info("Finished: {}", result);
        minecraft.stop();
    }

    private void next(Stage stage) {
        this.stage = stage;
        this.stageTicks = 0;
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (IOException e) {
            return 0;
        }
    }

    // watcher が書くジョブ
    // 昇天カット：リプレイの startTick から ticks の間、リス地点 (x, y, z) から昇る
    private record Ascent(int startTick, int ticks, int x, int y, int z) {
        static Ascent read(JsonObject json) {
            if (json == null) {
                return null;
            }
            return new Ascent(json.get("startTick").getAsInt(),
                    json.has("ticks") ? json.get("ticks").getAsInt() : 160,
                    json.get("x").getAsInt(), json.get("y").getAsInt(), json.get("z").getAsInt());
        }
    }

    private record Job(Path replay, Path output, Path result, UUID target, int startTick, int endTick, int deathTick,
                       int width, int height, double fps, int bitrate, boolean audio, Ascent ascent) {
        static Job read(Path file) throws IOException {
            JsonObject json = new Gson().fromJson(Files.readString(file, StandardCharsets.UTF_8), JsonObject.class);
            return new Job(Path.of(json.get("replay").getAsString()),
                    Path.of(json.get("output").getAsString()),
                    Path.of(json.get("result").getAsString()),
                    UUID.fromString(json.get("target").getAsString()),
                    json.get("startTick").getAsInt(),
                    json.get("endTick").getAsInt(),
                    json.has("deathTick") ? json.get("deathTick").getAsInt() : -1,
                    json.has("width") ? json.get("width").getAsInt() : 1280,
                    json.has("height") ? json.get("height").getAsInt() : 720,
                    json.has("fps") ? json.get("fps").getAsDouble() : 30.0,
                    json.has("bitrate") ? json.get("bitrate").getAsInt() : 1_800_000,
                    !json.has("audio") || json.get("audio").getAsBoolean(),
                    json.has("ascent") && json.get("ascent").isJsonObject() ? Ascent.read(json.getAsJsonObject("ascent")) : null);
        }
    }
}
