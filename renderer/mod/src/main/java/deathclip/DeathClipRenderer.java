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
import net.minecraft.client.Minecraft;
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

    private enum Stage { WAIT_TITLE, WAIT_REPLAY, WAIT_WORLD, EXPORTING, EXPORTING_ASCENT, DONE }
    // 昇天カット：リス地点の目の高さから、この高さ（ブロック）まで昇る。真下を向いたまま、この角度だけゆっくり回る
    private static final double ASCENT_START_HEIGHT = 1.8;
    private static final double ASCENT_END_HEIGHT = 90.0;
    private static final float ASCENT_TURN_DEGREES = 120.0f;
    // 死んですぐ抜けた人の録画は GAME OVER がほとんど映らずに終わる。死亡後の映像がこのティック数より短ければ、
    // 最後の画面をこの秒数だけ止めてから昇天カットに移る
    private static final int HOLD_IF_SHORTER_TICKS = 40;
    private static final float HOLD_SECONDS = 2.5f;

    private Job job;
    private Path jobFile;
    private Stage stage = Stage.WAIT_TITLE;
    private int stageTicks;
    private long startedAt;
    // 視点を付ける相手（ジョブなしで起動したときは null。ReplayServerSpectateMixin が使う）
    private static volatile UUID target;
    // true のあいだは観戦をやめさせる（昇天カットではカメラのキーフレームで動かすため）
    private static volatile boolean releaseCamera;

    public static UUID target() {
        return target;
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
                case EXPORTING_ASCENT -> waitAscent(minecraft);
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
        Files.deleteIfExists(ascentCut());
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
        try {
            startAscent(minecraft);
        } catch (Throwable t) {
            // 昇天カットが作れなくても、1 カット目だけで投稿する
            LOGGER.error("Could not start the ascent cut; posting the first cut only", t);
            useFirstCutOnly(minecraft);
        }
    }

    // 昇天カット：リス地点の近くにいた頃のリプレイで、真下を向いたカメラをリス地点から上空へ昇らせる
    private void startAscent(Minecraft minecraft) {
        ReplayServer server = Flashback.getReplayServer();
        int total = server.getTotalReplayTicks();
        Ascent ascent = job.ascent;
        int start = Math.max(0, Math.min(ascent.startTick, total - ascent.ticks));
        int end = Math.min(total, start + ascent.ticks);
        if (end - start < 20) {
            throw new IllegalStateException("the replay is too short for the ascent cut");
        }
        double x = ascent.x + 0.5;
        double z = ascent.z + 0.5;
        double y = ascent.y;

        EditorState editorState = EditorStateManager.getCurrent();
        long stamp = editorState.acquireWrite();
        try {
            EditorScene scene = editorState.getCurrentScene(stamp);
            scene.keyframeTracks.clear();
            KeyframeTrack camera = new KeyframeTrack(CameraKeyframeType.INSTANCE);
            // ゆっくり浮き上がり、途中で速く昇り、上空でまたゆっくりになって町を見せる（Flashback の EASE_IN は「到着側で減速」なので使わない）
            camera.keyframesByTick.put(start, new CameraKeyframe(new Vector3d(x, y + ASCENT_START_HEIGHT, z),
                    0.0f, 90.0f, 0.0f, InterpolationType.EASE_IN_OUT));
            camera.keyframesByTick.put(end, new CameraKeyframe(new Vector3d(x, y + ASCENT_END_HEIGHT, z),
                    ASCENT_TURN_DEGREES, 90.0f, 0.0f, InterpolationType.EASE_IN_OUT));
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

        // 観戦をやめさせる（ReplayServerSpectateMixin が見る）
        target = null;
        releaseCamera = true;

        ExportSettings settings = new ExportSettings("deathclip-ascent", editorState.copy(),
                new Vec3(x, y + ASCENT_START_HEIGHT, z), 0.0f, 90.0f,
                job.width, job.height, start, end,
                ExportProjection.PERSPECTIVE, 1.0f,
                job.fps, true, false,
                // ホットバーなどの画面表示は出さない（noGui）
                VideoContainer.MP4, VideoCodec.H264, pickEncoder(), job.bitrate, false, false, true,
                true, job.audio ? AudioCodec.AAC : null,
                ascentCut(), null);
        LOGGER.info("Starting the ascent cut at {} {} {}, ticks {}-{}", ascent.x, ascent.y, ascent.z, start, end);
        next(Stage.EXPORTING_ASCENT);
        Flashback.EXPORT_JOB = new ExportJob(settings);
    }

    private void waitAscent(Minecraft minecraft) {
        if (Flashback.EXPORT_JOB != null) {
            return;
        }
        if (!Files.isRegularFile(ascentCut()) || size(ascentCut()) == 0) {
            LOGGER.error("The ascent cut was not written; posting the first cut only");
            useFirstCutOnly(minecraft);
            return;
        }
        try {
            concat(firstCut(), ascentCut(), job.output);
            Files.deleteIfExists(firstCut());
            Files.deleteIfExists(ascentCut());
            finish(minecraft, true, null);
        } catch (Throwable t) {
            LOGGER.error("Could not join the two cuts; posting the first cut only", t);
            useFirstCutOnly(minecraft);
        }
    }

    private void useFirstCutOnly(Minecraft minecraft) {
        try {
            Files.move(firstCut(), job.output, StandardCopyOption.REPLACE_EXISTING);
            Files.deleteIfExists(ascentCut());
            finish(minecraft, true, null);
        } catch (IOException e) {
            finish(minecraft, false, "could not move " + firstCut() + ": " + e);
        }
    }

    // 同じ設定で書き出した 2 本を、再エンコードせずにつなぐ（ffmpeg の concat と同じ）
    private static void concat(Path first, Path second, Path output) throws Exception {
        Path list = output.resolveSibling(output.getFileName() + ".concat.txt");
        Files.writeString(list, "file '" + escape(first) + "'\nfile '" + escape(second) + "'\n", StandardCharsets.UTF_8);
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

    private Path ascentCut() {
        return job.output.resolveSibling(job.output.getFileName() + ".cut2.mp4");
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
