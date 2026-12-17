package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Детерминированное ядро 11-шагового нейрообхода героев и снаряжения (без зависимостей от Android UI/Looper).
 * Объединяет три компактные свёрточные модели:
 *   - Модуль 1 (SceneUiCnn): сцена, флаги оверлеев/вкладок, плавающие координаты кнопок и запретных зон;
 *   - Модуль 2 (HeroIdCnn): идентификация всех 31 героев по портрету в сетке и на личной карточке;
 *   - Модуль 3 (RuTextOcrCnn + DigitOcr): русские имена, уровни, БМ, статы и проценты с защитой от баннеров.
 *
 * Жёсткие правила безопасности (fail-closed):
 *   1) Модальное окно ошибки / системный диалог -> немедленная остановка (STOP_ERROR_MODAL).
 *   2) Неподтверждённая сцена после повторов стабилизации -> остановка без нажатий (STOP_UNKNOWN_SCENE).
 *   3) Попадание любого запланированного касания в запретную зону (БМ, кнопки траты/прокачки/замены) -> вето и стоп.
 *   4) Расхождение портрета и незакрытого баннером имени -> запрет записи в профиль и стоп (STOP_IDENTITY_CONFLICT).
 *   5) Достижение закрытого героя («Получить») -> чистое завершение без нажатия «Получить» (FINISHED_LOCKED_BOUNDARY).
 */
final class HeroInspectorEngine {
    static final String ACT_NONE = "none";
    static final String ACT_WAIT = "wait";
    static final String ACT_TAP = "tap";
    static final String ACT_SWIPE = "swipe";
    static final String ACT_BACK = "back";
    static final String ACT_FINISH = "finish";
    static final String ACT_STOP = "stop";

    static final int MAX_SETTLE_RETRIES = 3;
    static final int MAX_NEXT_HERO_RETRIES = 5;

    static final String[] SLOT_KEYS = {"tl", "bl", "tr", "br"};
    static final String[] STAT_KEYS = {"attack", "health", "defense", "leadership"};

    enum HeroSubPhase {
        SUMMARY_AND_ID,
        STAT_READ_SKIP_RECOVERY,
        STAT_POPUPS,
        STATS_CHART_OPEN,
        STATS_CHART_SCROLL,
        STATS_CHART_CLOSE,
        EXCL_WEAPON_OPEN,
        EXCL_WEAPON_READ_CLOSE,
        EXCL_WEAPON_CLOSE_VERIFY,
        EQUIP_SLOTS,
        EQUIP_DIALOG_UPGRADE_READ,
        EQUIP_DIALOG_BASE_INFO_OPEN,
        EQUIP_DIALOG_BASE_INFO_CLOSE,
        EQUIP_DIALOG_PROMOTE_TAB,
        EQUIP_DIALOG_CLOSE,
        HERO_SUBTABS,
        NEXT_HERO
    }

    static final class PlannedAction {
        final String kind;
        final float x0, y0, x1, y1;
        final long durationMs;
        final String seenSummary;
        final String decisionReason;
        final String targetLabel;
        final JSONObject completedHeroRecord;

        private PlannedAction(String kind, float x0, float y0, float x1, float y1, long durationMs,
                              String seenSummary, String decisionReason, String targetLabel,
                              JSONObject completedHeroRecord) {
            this.kind = kind;
            this.x0 = x0;
            this.y0 = y0;
            this.x1 = x1;
            this.y1 = y1;
            this.durationMs = durationMs;
            this.seenSummary = seenSummary;
            this.decisionReason = decisionReason;
            this.targetLabel = targetLabel;
            this.completedHeroRecord = completedHeroRecord;
        }

        static PlannedAction tap(float x, float y, String seen, String reason, String target) {
            return new PlannedAction(ACT_TAP, x, y, x, y, 65L, seen, reason, target, null);
        }

        static PlannedAction swipe(float x0, float y0, float x1, float y1, long ms,
                                   String seen, String reason, String target) {
            return new PlannedAction(ACT_SWIPE, x0, y0, x1, y1, ms, seen, reason, target, null);
        }

        static PlannedAction back(String seen, String reason, String target) {
            return new PlannedAction(ACT_BACK, 0f, 0f, 0f, 0f, 0L, seen, reason, target, null);
        }

        static PlannedAction waitSettle(String seen, String reason) {
            return new PlannedAction(ACT_WAIT, 0f, 0f, 0f, 0f, 450L, seen, reason, "Ожидание стабилизации экрана", null);
        }

        static PlannedAction waitFor(String seen, String reason, long ms) {
            return new PlannedAction(ACT_WAIT, 0f, 0f, 0f, 0f, ms, seen, reason, "Ожидание стабилизации экрана", null);
        }

        static PlannedAction finish(String seen, String reason, JSONObject heroRec) {
            return new PlannedAction(ACT_FINISH, 0f, 0f, 0f, 0f, 0L, seen, reason, "Маршрут завершён", heroRec);
        }

        static PlannedAction stop(String seen, String reason) {
            return new PlannedAction(ACT_STOP, 0f, 0f, 0f, 0f, 0L, seen, reason, "Нажатие запрещено", null);
        }

        PlannedAction withCompletedHero(JSONObject rec) {
            return new PlannedAction(kind, x0, y0, x1, y1, durationMs, seenSummary, decisionReason, targetLabel, rec);
        }
    }

    /** Evidence for screenshot retention only; never authorizes a game action. */
    static final class ScreenshotExpectation {
        final String scene, flag, previousHero;
        final float flagValue;
        final float[] chartBefore;
        final boolean retainEvidence;
        ScreenshotExpectation(String scene, String flag, float flagValue, String previousHero, float[] chartBefore, boolean retainEvidence) {
            this.scene = scene; this.flag = flag; this.flagValue = flagValue;
            this.previousHero = previousHero; this.chartBefore = chartBefore; this.retainEvidence=retainEvidence;
        }
    }

    ScreenshotExpectation screenshotExpectation(PlannedAction plan, Bitmap before) {
        String target = plan.targetLabel;
        String scene = null, flag = null, previousHero = null;
        float flagValue = 0f;
        float[] chart = null;
        if (ACT_SWIPE.equals(plan.kind) && target.startsWith("Таблица параметров (прокрутка")) {
            scene = "HERO_STATS_DIALOG";
            chart = computeChartViewportFingerprint(before);
        } else if (ACT_TAP.equals(plan.kind)) {
            if (target.equals("Кнопка «Мир»")) scene = "WORLD_MAP";
            else if (target.equals("Кнопка «Герой»")) scene = "HERO_LIST";
            else if (target.equals("Вкладка «Все»")) { scene = "HERO_LIST"; flag = "list_all_tab_active"; flagValue = 1f; }
            else if (target.equals("Вкладка «Звёзды»")) scene = "HERO_CARD_STARS";
            else if (target.equals("Вкладка «Навык»")) scene = "HERO_CARD_SKILL";
            else if (target.equals("Вкладка «Пробуждение»")) scene = "HERO_CARD_AWAKEN";
            else if (target.equals("Вкладка «Характеристики»")) scene = "HERO_CARD_STATS";
            else if (target.equals("Кнопка диаграммы параметров")) scene = "HERO_STATS_DIALOG";
            else if (target.equals("Слот эксклюзивного оружия")) scene = "EXCLUSIVE_WEAPON_DIALOG";
            else if (target.startsWith("Слот снаряжения «")) scene = "EQUIPMENT_DIALOG";
            else if (target.startsWith("Параметр «")) scene = "STAT_POPUP";
            else if (target.equals("Кнопка «!» базовых характеристик")) {
                scene = "EQUIPMENT_DIALOG"; flag = "equip_inner_stats_open"; flagValue = 1f;
            } else if (target.equals("Кнопка «✕» окна базовых характеристик")) {
                scene = "EQUIPMENT_DIALOG"; flag = "equip_inner_stats_open";
            } else if (target.equals("Верхняя вкладка «Повысить»")) {
                scene = "EQUIPMENT_DIALOG"; flag = "equip_promote_tab_active"; flagValue = 1f;
            } else if (target.equals("Кнопка «✕» окна снаряжения")
                    || target.equals("Кнопка «✕» таблицы параметров")
                    || target.equals("Кнопка «✕» эксклюзивного оружия")
                    || target.startsWith("Повторное нажатие «")
                    || target.equals("Повторное закрытие окна показателя")) scene = "HERO_CARD_STATS";
            else if (target.equals("Стрелка следующего героя «>»") && plan.completedHeroRecord != null) {
                scene = "HERO_CARD_STATS";
                previousHero = plan.completedHeroRecord.optString("name");
            } else if (target.startsWith("Карточка первого героя «")) scene = "HERO_CARD_STATS";
        }
        // Unknown action/expectation: retain diagnostics, never guess success.
        return scene == null ? null : new ScreenshotExpectation(scene, flag, flagValue, previousHero, chart,
            target.startsWith("Таблица параметров") || target.contains("таблицы параметров")
                || target.contains("диаграммы параметров") || target.startsWith("Параметр «")
                || target.startsWith("Повторное нажатие «") || target.contains("окна показателя")
                || (target.startsWith("Вкладка «") && HeroScreen.active(before,HeroScreen.tabs(before))==2));
    }

    boolean screenshotExpectationObserved(ScreenshotExpectation expected, Bitmap current, PlannedAction next) {
        if (expected == null || current == null || next == null || ACT_STOP.equals(next.kind) || ACT_WAIT.equals(next.kind)) return false;
        SceneUiCnn.SceneResult sr = sceneCnn.analyze(current);
        if (sr.hasBlockingErrorModal() || sr.helperOverlayDetected || sr.sceneConfidence < 0.75f
                || !expected.scene.equals(sr.scene)) return false;
        if (expected.flag != null) {
            float probability = sr.flag(expected.flag);
            if (expected.flagValue > 0f ? probability < 0.80f : probability > 0.20f) return false;
        }
        if (expected.chartBefore != null && meanAbsDiff(expected.chartBefore, computeChartViewportFingerprint(current)) < 2.3f) return false;
        if (expected.previousHero != null && (curHeroNameRu == null || curHeroNameRu.isEmpty()
                || expected.previousHero.equals(curHeroNameRu))) return false;
        return true;
    }

    private final SceneUiCnn sceneCnn;
    private final HeroIdCnn heroCnn;
    private final RuTextOcrCnn ocrCnn;
    private final EquipmentObservationStore rawEquipStore;
    private final VerifiedEquipmentCache verifiedEquipCache;

    // Состояние маршрута (шаги 1..11)
    private boolean enteredThroughRoster = false;
    private String previousRosterGrid = null;
    private int rosterSwipes = 0, rosterStableFrames = 0;
    private boolean rosterProbeDown = true, rosterMovementSeen = false, rosterTopMovementSeen = false;
    private List<HeroIdCnn.GridDetection> previousRosterCards, rosterStartCards;
    private float[] previousRosterProfile, rosterStartProfile;
    private int firstHeroOpenRetries = 0;
    /** Находка 39 (a82895dc): повторный тап по плитке первого героя может прийти, когда карточка уже
     * открывается, — тогда он попадает в слот оружия и через секунду открывает окно снаряжения. */
    private boolean firstHeroRetryTapped = false;
    private int summaryDialogCloseRetries = 0;
    private int portraitLoadRetries = 0;
    private int skillEvidenceFrames = 0;
    private int skillEvidenceAttempts = 0;
    private String previousSkillEvidence = null;
    private final Set<String> skillEvidenceSources = new HashSet<String>();
    // Находка 43: независимое подтверждение вкладки «Пробуждение» (две разные съёмки).
    private int awakenEvidenceFrames = 0;
    private int awakenEvidenceAttempts = 0;
    private String previousAwakenEvidence = null;
    private final Set<String> awakenEvidenceSources = new HashSet<String>();
    private int settleRetries = 0;
    private int nextHeroRetries = 0;
    private final Set<String> visitedHeroCodes = new HashSet<String>();
    private String lastFinishedHeroCode = null;
    private int heroIdentityConfirmations = 0;
    /** Сколько раз на карточке подтверждена личность нового, ещё не осмотренного героя. */
    int heroIdentityConfirmations() { return heroIdentityConfirmations; }

    // Текущий осматриваемый герой
    private HeroSubPhase subPhase = HeroSubPhase.SUMMARY_AND_ID;
    private String curHeroCode = null;
    private int curHeroId = 0;
    private String curHeroNameRu = null;
    private String curHeroRarity = null;
    /** Надпись редкости на карточке (только для показа иконки, правила обхода её не используют). */
    private String curHeroCardRarity = null;
    private String curHeroBm = null;
    private String curHeroLevel = null;
    private JSONObject curHeroObs = null;
    private JSONObject statReadDiagnostic;
    private boolean statReadRejected;
    private boolean statSkipNeedsOwnershipProof;
    private int statSkipRecoveryAttempts;
    private int statReadErrorCount;
    private String statSkipLastSource;
    private final Set<String> statReadSkippedHeroCodes = new HashSet<String>();

    JSONObject currentStatReadDiagnostic() {
        try { return statReadDiagnostic == null ? null : new JSONObject(statReadDiagnostic.toString()); }
        catch (JSONException e) { throw new IllegalStateException("Диагностика характеристик повреждена", e); }
    }
    int statReadSkippedCount() { return statReadSkippedHeroCodes.size(); }
    int statReadErrorCount() { return statReadErrorCount; }

    private boolean[] curHeroSlotEquipped = null;
    private float[][] curHeroSlotSigs = null;
    private String[] curHeroSlotBadgeLevels = null;
    private boolean curHeroHasExclWeapon = false;
    private float[] curHeroExclWeaponSig = null;
    /** UR-герои: число нижних вкладок (3 или 4 с «Пробуждением»), прочитанное на карточке этого героя; -1 — не прочитано. */
    private int curHeroTabCount = -1;
    private boolean curHeroAwakenTabVisited = false;
    private int exclSlotRecheckWaits = 0;
    private boolean curHeroAllEquipSlotsVerified = false;

    private int statPopupIndex = 0;
    private boolean[] statPopupDone = new boolean[4];
    /** Cross-checked card numbers (attack/health/defense/leadership) of the hero being inspected; -1 = none. */
    private final long[] cardStatTotals = {-1L, -1L, -1L, -1L};
    private boolean statPopupOpen = false;
    private int statPopupCloseRetries = 0;
    private int statPopupOpenWaitRetries = 0;
    private int statPopupOcclusionRetries = 0;
    private float lastStatTapX = 0f;
    private float lastStatTapY = 0f;

    private Boolean lastChartClosedAtBottom = null;
    private boolean chartScrollDown = true;
    private boolean chartRewoundFromMiddle = false;
    private int chartScrollCount = 0;
    private int chartOpenWaitRetries = 0;
    private int chartRecoveryAttempts = 0;
    private int squadReadRetries = 0;
    static final int SQUAD_BANNER_RETRIES = 4;
    static final long SQUAD_BANNER_WAIT_MS = 900L;
    private int chartToastWaitRetries = 0;
    private int chartCloseRetries = 0;
    private float lastChartTapX = 0f;
    private float lastChartTapY = 0f;
    private float[] prevChartBottomFp = null;
    private static final int MAX_CHART_SCROLLS = 16;

    private int exclWeaponOpenWaitRetries = 0;
    private int exclWeaponCloseRetries = 0;
    private int equipDialogOpenWaitRetries = 0;
    private int equipDialogCloseRetries = 0;
    private int unexpectedPopupDismissRetries = 0;
    private int carouselFadeWaitRetries = 0;

    private static final String[] STAT_NAMES_RU = {"Атака", "Здоровье", "Защита", "Лидерство"};
    private static final int MAX_POPUP_OCCLUSION_RETRIES = 3;

    private int equipSlotIndex = 0;
    private float[][] curEquipSlotBoxes = null; // 4 x [x0, y0, x1, y1]
    private boolean[] curHeroSlotDone = null;
    private EquipmentTable.IconRead[] curHeroIconReads = null;
    private EquipmentTable.EquipEntry[] curHeroDialogResolved = null;
    private boolean[] curHeroSlotFromCache = null;
    private boolean curHeroEquipCacheRejected = false;
    private int curHeroDialogsOpenedCount = 0;
    private float[] curSlotSig = null;
    private String curSlotBadgeLevel = "";
    private byte[] curSlotIconPng = null;
    private JSONObject curSlotDetails = null;
    private String curSlotObservationId = null;
    private boolean curSlotUpgradeOk = false;
    private boolean curSlotBaseStatsOk = false;
    private boolean curSlotPromoteOk = false;

    private int pendingHeroTab = -1;
    private int subTabWaitRetries = 0;
    private int subTabTapRetries = 0;
    private int subTabOverlayWaitRetries;
    // The game's scrolling news ticker crosses the top of the card for tens of seconds (11.12 Марлена:
    // still there after six quick waits, run stopped). It gets its own slower, longer budget.
    static final int MAX_SUBTAB_OVERLAY_WAITS=6, MAX_BANNER_WAITS=30;
    static final long BANNER_WAIT_MS=1000L;
    private int subTabBannerWaitRetries;
    // Same ticker on the main screen (start) and over the hero name (identity): bounded waits too.
    private int landingBannerWaits, identityBannerWaits;
    // Skill walk: every combat skill is selected and its level is read only from
    // its own description (two fresh matching frames per skill).
    private boolean skillWalkActive;
    // skillWalkSlot indexes skillWalkOrder (physical icons), not the icon itself.
    private int skillWalkSlot,skillWalkCount,skillWalkTaps,skillWalkFramesSinceTap,skillWalkAttempts,skillWalkMatches;
    private String skillWalkPrevKey;
    private int[] skillWalkLevels,skillWalkCaps,skillWalkOrder;
    private JSONArray skillWalkReads;
    private final Set<String> skillWalkSources=new HashSet<String>();
    private float pendingTabX;
    private boolean heroSkillsObserved = false;
    private boolean returningToWorld = false;
    private int returnAttempts = 0;
    private static final int MAX_RETURN_ATTEMPTS = 10;
    private static final long ABS_STAT_TOLERANCE = ProfileDb.ABS_STAT_TOLERANCE;
    private int subTabCursor = 1; // 1 = Звёзды, 2 = Навык, 3 = Пробуждение (если есть), 4 = возврат на Характеристики

    HeroInspectorEngine(SceneUiCnn sceneCnn, HeroIdCnn heroCnn, RuTextOcrCnn ocrCnn,
                        EquipmentObservationStore rawEquipStore, VerifiedEquipmentCache verifiedEquipCache) {
        this.sceneCnn = sceneCnn;
        this.heroCnn = heroCnn;
        this.ocrCnn = ocrCnn;
        this.rawEquipStore = rawEquipStore;
        this.verifiedEquipCache = verifiedEquipCache;
    }

    Set<String> getVisitedHeroCodes() {
        return Collections.unmodifiableSet(visitedHeroCodes);
    }

    private String sceneInputTrace = "not_analyzed";
    private String resolutionCandidateScene, resolutionCandidateSource;
    private int resolutionConfirmationAttempts;
    String currentSceneInputTrace() { return sceneInputTrace; }

    // Resizing ONE image is not two independent optical observations.
    private PlannedAction resolutionRecoveryGate(SceneUiCnn.SceneResult sr, String sourceRef) {
        if (!sr.resolutionRecovered) {
            resolutionCandidateScene = resolutionCandidateSource = null;
            if (!"UNKNOWN".equals(sr.scene) && sr.sceneConfidence >= .55f) resolutionConfirmationAttempts = 0;
            return null;
        }
        if (sourceRef == null || sourceRef.trim().isEmpty())
            return PlannedAction.stop(formatSeen(sr), "Нет источника кадра для независимой проверки разрешения — стоп");
        if (++resolutionConfirmationAttempts > 4)
            return PlannedAction.stop(formatSeen(sr), "Сцена на дополнительных разрешениях не подтверждена новыми кадрами — стоп");
        if (sr.scene.equals(resolutionCandidateScene) && !sourceRef.equals(resolutionCandidateSource)) {
            resolutionCandidateScene = resolutionCandidateSource = null;
            resolutionConfirmationAttempts = 0;
            return null;
        }
        resolutionCandidateScene = sr.scene;
        resolutionCandidateSource = sourceRef;
        return PlannedAction.waitSettle(formatSeen(sr), "Дополнительные разрешения согласованы; жду новый независимый кадр (1/2)");
    }

    PlannedAction step(Bitmap bm, String sourceRef) {
        statReadDiagnostic=null;
        if (bm == null || bm.getWidth() < 64 || bm.getHeight() < 64) {
            sceneInputTrace = "frame_unavailable";
            resolutionCandidateScene = resolutionCandidateSource = null;
            return PlannedAction.stop("Пустой или повреждённый кадр", "Кадр недоступен — автопроход остановлен");
        }
        SceneUiCnn.SceneResult sr = sceneCnn.analyze(bm);
        sceneInputTrace = sr.inputTrace;
        PlannedAction resolutionGate = resolutionRecoveryGate(sr, sourceRef);
        if (resolutionGate != null) {
            skillDiagnostic = null; skillEvidenceFrames = 0;
            skillWalkMatches=0; skillWalkPrevKey=null;
            return resolutionGate;
        }
        return stepAnalyzed(bm,sr,sourceRef);
    }

    // Shared dispatcher also exercised by route tests with recorded native results.
    // Production always obtains sr from sceneCnn.analyze above; never rewrites it.
    private PlannedAction stepAnalyzed(Bitmap bm, SceneUiCnn.SceneResult sr, String sourceRef) {
        String seen = formatSeen(sr);
        skillDiagnostic=null;
        statReadDiagnostic=null;
        skillFrameSource=sourceRef;
        if(subPhase==HeroSubPhase.HERO_SUBTABS && pendingHeroTab==2)ensureSkillDiagnostic(bm,sr);

        // 1. Глобальный вентиль безопасности: модальные окна ошибок / уведомлений
        if (sr.hasBlockingErrorModal()) {
            skillEvidenceFrames=0;
            return PlannedAction.stop(seen, "Обнаружено системное или игровое модальное окно — автопроход немедленно остановлен");
        }

        // 2. Проверка уверенности сцены (допускаем до MAX_SETTLE_RETRIES повторов на анимацию перехода)
        // Narrow exception for an already-dispatched SKILL tab only. This does not
        // change the CNN result or permit an arbitrary low-confidence route: the
        // ordinary subtab handler still requires two distinct matching captures.
        // The level walk carries its own structural proof per frame (active «Навык» tab,
        // identity, one framed icon, description read at two scales, fresh frames), so a
        // SKILL/STARS/LOCKED disagreement between scene resolutions cannot stall it.
        if (skillWalkActive && enteredThroughRoster && !returningToWorld) {
            settleRetries = 0;
            return handleSkillWalk(bm,sr,seen,sourceRef);
        }
        if (sr.sceneConfidence < .55f && lowConfidenceSkillCandidate(bm,sr)) {
            settleRetries = 0;
            return handleHeroSubTabs(bm,sr,seen);
        }
        // Телефон 17.12 (1.0.72, 720x1560): та же вкладка «Пробуждение» непробуждённого Шэдоу, что и в находке 43,
        // но модель здесь ещё менее уверена (STATS/AWAKEN p .46–.58) — ниже порога ожидания, и обход вставал до
        // пиксельной проверки. Пропуск к ней — только при путанице STATS/AWAKEN на всех трёх масштабах; сама вкладка
        // по-прежнему принимается лишь по двум независимым кадрам (активная 4-я кнопка + панель «Lv.N»).
        if (sr.sceneConfidence < .55f && lowConfidenceAwakenCandidate(bm,sr)) {
            settleRetries = 0;
            return handleHeroSubTabs(bm,sr,seen);
        }
        if ("UNKNOWN".equals(sr.scene) || sr.sceneConfidence < 0.55f) {
            skillEvidenceFrames=0;
            if (++settleRetries <= MAX_SETTLE_RETRIES) {
                return PlannedAction.waitSettle(seen, "Экран в переходном состоянии (" + sr.scene + ") — жду стабилизации (" + settleRetries + "/" + MAX_SETTLE_RETRIES + ")");
            }
            return PlannedAction.stop(seen, "Экран не подтверждён моделью после ожидания — нажатия запрещены");
        }
        settleRetries = 0;

        if (subPhase == HeroSubPhase.STAT_READ_SKIP_RECOVERY)
            return recoverAfterStatReadFailure(bm, sr, seen, sourceRef);
        if (returningToWorld) return stepReturnToWorld(bm, sr, seen);

        // 3. Посадка в список героев и вкладку «Все» (Шаги 1..3), пока обход ещё не вошёл в карточку через список
        if (!enteredThroughRoster) {
            return stepLandingToFirstHero(bm, sr, seen);
        }

        // An owned hero's already-open SKILL can look like LOCKED to the CNN.
        // Only an in-flight skill inspection, weak LOCKED and FULL independent
        // evidence may reach the two-observation handler. Strong/real LOCKED,
        // landing, advancing and return-to-world retain the original boundary.
        if (subPhase==HeroSubPhase.HERO_SUBTABS && pendingHeroTab==2 && "HERO_CARD_LOCKED".equals(sr.scene)) {
            if(corroboratedSkillTab(bm,sr)!=null)return handleHeroSubTabs(bm,sr,seen);
            // A tab switch on an owned hero cannot establish the end of the roster,
            // even if the erroneous LOCKED prediction is very confident.
            skillEvidenceFrames=0;
            if(curHeroObs!=null)try {curHeroObs.put("skill_read_audit",EquipmentTable.skillReadAudit(bm,ocrCnn,curHeroNameRu));}catch(JSONException ignored) {}
            return PlannedAction.stop(seen,"Вместо навыков распознан закрытый герой, независимое чтение не подтверждено — стоп без записи и без границы списка");
        }

        // 4. Шаг 11: Граница закрытых героев («Получить»)
        // Orange also means "Улучшить" on OWNED heroes below max level.
        // Only a strong semantic LOCKED scene may finish; equipped items veto it.
        if ("HERO_CARD_LOCKED".equals(sr.scene)) {
            if (!confirmedLockedBoundary(sr, hasEquippedBadgeOnCard(bm, sr))) {
                return PlannedAction.stop(seen,
                    "Граница закрытых героев не подтверждена: неуверенная сцена или видна надетая экипировка — стоп без нажатия и без статуса успеха");
            }
            returningToWorld = true;
            return stepReturnToWorld(bm, sr, seen);
        }

        // 5. Исполнение шагов 4..10 внутри карточки героя и её дочерних окон
        return stepHeroInspection(bm, sr, seen, sourceRef);
    }

    private PlannedAction stepReturnToWorld(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        // Every decision uses the current frame, never a presumed number of Back presses.
        if (sr.helperOverlayDetected || sr.sceneConfidence < ("HERO_LIST".equals(sr.scene) ? 0.75f : 0.90f)
                || sr.sceneConfidence - sr.runnerUpConfidence < 0.20f) {
            if (++returnAttempts <= MAX_RETURN_ATTEMPTS)
                return PlannedAction.waitSettle(seen, "Возврат в мир: жду уверенного распознавания экрана");
            return PlannedAction.stop(seen, "Возврат в мир не подтверждён — без статуса успеха");
        }
        String hudScene = SceneUiCnn.confirmedMainHudScene(bm);
        if (("WORLD_MAP".equals(sr.scene) || "CITY".equals(sr.scene)) && !sr.scene.equals(hudScene)) {
            if (++returnAttempts <= MAX_RETURN_ATTEMPTS)
                return PlannedAction.waitSettle(seen, "Карта/территория: назначение нижней кнопки не подтвердило сцену — жду новый кадр");
            return PlannedAction.stop(seen, "Возврат в мир: нет согласия сцены и кнопки назначения — без статуса успеха");
        }
        if ("WORLD_MAP".equals(sr.scene)) {
            return PlannedAction.finish(seen, "Первый закрытый герой подтверждён; выход на карту мира проверен новым кадром — обход завершён"
                + (statReadErrorCount==0 ? "" : "; с ошибками чтения характеристик: " + statReadErrorCount
                    + ", пропущено без записи: " + statReadSkippedHeroCodes.size() + "; подробности в отчёте"), null);
        }
        if (++returnAttempts > MAX_RETURN_ATTEMPTS)
            return PlannedAction.stop(seen, "Лимит возврата в мир: переход не подтверждён — без статуса успеха");
        if ("CITY".equals(sr.scene)) {
            return safeTap(sr, 0.885f, 0.948f, seen,
                "После списка открылась территория — нажимаю «Мир» и проверю следующий кадр", "Кнопка «Мир»");
        }
        if ("HERO_LIST".equals(sr.scene) || "HERO_CARD_LOCKED".equals(sr.scene)) {
            return PlannedAction.back(seen, "Закрытый герой подтверждён — выхожу из раздела героев и проверяю экран", "Системное «Назад»");
        }
        return PlannedAction.stop(seen, "Неожиданный экран при возврате в мир — без нажатия и без статуса успеха");
    }

    static boolean confirmedLockedBoundary(SceneUiCnn.SceneResult sr, boolean hasEquippedBadge) {
        return sr != null && "HERO_CARD_LOCKED".equals(sr.scene)
            && sr.sceneConfidence >= 0.90f
            && sr.sceneConfidence - sr.runnerUpConfidence >= 0.20f
            && !hasEquippedBadge;
    }

    private boolean hasEquippedBadgeOnCard(Bitmap bm, SceneUiCnn.SceneResult sr) {
        for (float[] box : resolveFourEquipSlots(bm, sr)) {
            float[] reject = {Float.MAX_VALUE};
            String level = EquipmentTable.readBadgeLevelClean(bm, box, false, reject);
            // Lv.0 is equipped too. Failure to read a badge is NOT proof of ownership.
            if (level != null && !level.isEmpty() && reject[0] <= 22.5f) return true;
        }
        return false;
    }

    private PlannedAction stepLandingToFirstHero(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        // Шаг 1: старт с Города или Карты мира -> нажать нижнюю кнопку навигации «Герой»
        if ("CITY".equals(sr.scene) || "WORLD_MAP".equals(sr.scene)) {
            // A confident CNN label or its predicted box is not independent proof
            // of the HUD. Never fall back to fixed coordinates on an unknown frame.
            SceneUiCnn.UiBox nav = SceneUiCnn.locateMainHudHeroButton(bm);
            boolean banner = sr.flag("overlay_top_banner") >= .55f || RuTextOcrCnn.hasScrollingTopBanner(bm);
            // A scrolling news ticker over a confirmed HUD is transient: wait (bounded, no tap) instead of
            // stopping at once. The system/helper CNN also fires on the ticker, so only helper pixels veto.
            if (nav != null && banner && !sr.helperOverlayDetected) {
                if (++landingBannerWaits <= MAX_BANNER_WAITS)
                    return PlannedAction.waitFor(seen, "Шаг 1: по верху экрана идёт баннер игры — жду его ухода ("
                        + landingBannerWaits + "/" + MAX_BANNER_WAITS + ")", BANNER_WAIT_MS);
                return PlannedAction.stop(seen, "Шаг 1: баннер не ушёл — нажатие «Герой» запрещено");
            }
            if (nav == null || sr.helperOverlayDetected || sr.flag("overlay_system_or_helper") >= .55f || banner) {
                return PlannedAction.stop(seen, "Главный экран или кнопка «Герой» не подтверждены — нажатие запрещено");
            }
            landingBannerWaits = 0;
            return safeTap(sr, nav.cx, nav.cy, seen, "Шаг 1: открываю раздел «Герои» с главного экрана (" + sr.scene + ")", "Кнопка «Герой»");
        }

        // Если запуск произошёл при открытом модальном окне поверх карточки — сначала безопасно закрыть окно
        if ("HERO_STATS_DIALOG".equals(sr.scene) || "EQUIPMENT_DIALOG".equals(sr.scene) || "EXCLUSIVE_WEAPON_DIALOG".equals(sr.scene)) {
            SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.30f);
            if (closeX != null) {
                return safeTap(sr, closeX.cx, closeX.cy, seen, "Шаг 1: закрываю открытое диалоговое окно для возврата к списку", "Кнопка закрытия «✕»");
            }
            return PlannedAction.back(seen, "Шаг 1: закрываю диалоговое окно системным «Назад»", "Системное «Назад»");
        }
        if ("STAT_POPUP".equals(sr.scene)) {
            return safeTap(sr, 0.27f, 0.17f, seen, "Шаг 1: закрываю всплывающую подсказку параметра касанием пустой зоны неба", "Пустое место закрытия подсказки");
        }

        // Если старт на открытой карточке героя — выходим к списку героев системным «Назад», чтобы проверить вкладку «Все»
        if (sr.scene.startsWith("HERO_CARD_")) {
            return PlannedAction.back(seen, "Шаг 1: возврат с карточки героя к списку для выбора вкладки «Все» и первого героя", "Системное «Назад»");
        }

        // Шаг 2 и Шаг 3 на экране списка героев (HERO_LIST)
        if ("HERO_LIST".equals(sr.scene)) {
            boolean allActive = sr.flag("list_all_tab_active") >= 0.52f || isAllTabBright(bm, sr.box("list_all_tab", 0.25f));
            if (!allActive) {
                SceneUiCnn.UiBox tabAll = sr.box("list_all_tab", 0.25f);
                float tx = tabAll != null ? tabAll.cx : 0.140f;
                float ty = tabAll != null ? tabAll.cy : 0.098f;
                return safeTap(sr, tx, ty, seen, "Шаг 2: переключаю фильтр списка героев на вкладку «Все»", "Вкладка «Все»");
            }

            // Шаг 3: сканирование 4-колоночной сетки портретов HeroIdCnn и открытие верхнего левого героя
            List<HeroIdCnn.GridDetection> grid = heroCnn.scanHeroListGrid(bm, 0.78f);
            if (grid.isEmpty()) {
                return PlannedAction.stop(seen, "Список героев открыт, но сетка портретов не подтверждена моделью — стоп");
            }
            PlannedAction rewind = rewindRoster(grid, seen, bm);
            if (rewind != null) return rewind;
            HeroIdCnn.GridDetection topHero = grid.get(0);
            enteredThroughRoster = true;
            firstHeroOpenRetries = 0;
            firstHeroRetryTapped = false;
            summaryDialogCloseRetries = 0;
            resetHeroState();
            return safeTap(
                sr, topHero.tapX, topHero.tapY, seen,
                "Шаг 3: вкладка «Все» активна, найдено портретов: " + grid.size()
                    + "; открываю первого героя («" + topHero.match.nameRu + "», p=" + fmt2(topHero.match.confidence) + ")",
                "Карточка первого героя «" + topHero.match.nameRu + "»"
            );
        }

        return PlannedAction.stop(seen, "Неожиданная сцена до входа в список героев (" + sr.scene + ") — стоп");
    }

    /** Do not confuse first visible portrait with first roster hero. A bidirectional
     * probe proves scrolling works before two unchanged top-seeking swipes may
     * establish a boundary (one, when the return landed exactly on the pre-probe frame). Failed gestures and non-scrollable/unknown lists stop. */
    private PlannedAction rewindRoster(List<HeroIdCnn.GridDetection> grid, String seen) {
        return rewindRoster(grid, seen, null);
    }

    private PlannedAction rewindRoster(List<HeroIdCnn.GridDetection> grid, String seen, Bitmap bm) {
        StringBuilder signature = new StringBuilder();
        for (HeroIdCnn.GridDetection d : grid) {
            signature.append(d.col).append(':').append(d.match.classIdx).append('@')
                .append(Math.round(d.tapY * 100)).append(';');
        }
        String current = signature.toString();
        // Finding 35: at the top the game list settles ±1 px after each overscroll; the grid
        // detector snaps to its 0.014 stride, so the exact signature alternated between two
        // values (plus a spurious extra card) and three equal frames never occurred — every run
        // started inside the roster swiped forever (13.12, 20:9). Stillness = the same heroes in
        // the same columns, none moved by the motion threshold (.025), not identical rounding.
        // Finding 37 (13.12, 1.0.62): already at the top, 06b365cc returned 4 times and b5939146 6 times
        // although the report frames of every return after the first are pixel-identical (±1 px). The
        // phone's detector positions differ from the report JPEGs (Марлена tapped at .271 there, .243/.257
        // here), so on the phone some of those frames failed the .025 test and reset stillness.
        // Stillness is also accepted from the list pixels themselves: the best vertical alignment of
        // the two frames is zero, with the same heroes in the same columns. The pixels are exact where
        // the detector is not: a pixel-still frame also cancels detector "motion", so two-step jitter can
        // neither reset stillness nor fake the movement that proves scrolling.
        float[] profile = rosterProfile(bm);
        boolean pixelStill = profilesStill(previousRosterProfile, profile)
            && sameRosterHeroes(previousRosterCards, grid);
        int movement = pixelStill ? 0 : rosterMotion(previousRosterCards, grid);
        boolean same = current.equals(previousRosterGrid) || rosterStill(previousRosterCards, grid) || pixelStill;
        if (rosterStartCards == null) {
            rosterStartCards = new ArrayList<>(grid);
            rosterStartProfile = profile;
        }
        if (rosterProbeDown && movement < 0) rosterMovementSeen = true;
        if (!rosterProbeDown && movement > 0) rosterTopMovementSeen = true;
        rosterStableFrames = same ? rosterStableFrames + 1 : 0;
        previousRosterGrid = current;
        previousRosterCards = new ArrayList<>(grid);
        previousRosterProfile = profile;
        // Finding 37: the usual case starts at the top. The return swipe is longer than the probe, yet
        // the list came back exactly to the frame from before the probe and then did not move on the
        // next swipe — two independent signs of the edge. One still frame is then enough; a list that
        // started lower (the return does not land on the start frame) still needs two still frames.
        boolean backAtStart = rosterStableFrames >= 1 && rosterTopMovementSeen
            && profilesStill(rosterStartProfile, profile) && sameRosterHeroes(rosterStartCards, grid);
        if (rosterProbeDown && (rosterMovementSeen || rosterStableFrames >= 2)) {
            rosterProbeDown = false;
            rosterStableFrames = 0;
        } else if (!rosterProbeDown && backAtStart) {
            return null;
        } else if (!rosterProbeDown && rosterStableFrames >= 2) {
            if (rosterTopMovementSeen) return null;
            return PlannedAction.stop(seen, "Прокрутка списка не подтверждена — начало списка неизвестно, стоп без успеха");
        }
        if (++rosterSwipes > 24) {
            return PlannedAction.stop(seen, "Не удалось подтвердить начало списка за 24 жеста — стоп без успеха");
        }
        // Starting on a gutter can complete at the Android level without the
        // game's list receiving the drag. Use the centre of a recognized card,
        // with enough travel remaining inside the list, never a guessed point.
        HeroIdCnn.GridDetection start = null;
        float desiredY = rosterProbeDown ? .65f : .42f;
        for (HeroIdCnn.GridDetection d : grid) {
            if (d.tapX < .08f || d.tapX > .92f || d.tapY < (rosterProbeDown ? .55f : .27f)
                    || d.tapY > (rosterProbeDown ? .74f : .52f)) continue;
            if (start == null || Math.abs(d.tapY - desiredY) < Math.abs(start.tapY - desiredY)) start = d;
        }
        if (start == null) return PlannedAction.stop(seen,
            "Нет подтверждённой карточки для безопасного жеста списка — стоп без успеха");
        return PlannedAction.swipe(start.tapX, start.tapY,
            start.tapX, rosterProbeDown ? .35f : .78f, 650L, seen,
            rosterProbeDown ? "Проверяю движение списка перед возвратом в начало"
                : "Возвращаю список героев в начало; проверяю границу новым кадром",
            "Прокрутка списка героев");
    }

    static final int ROSTER_PROFILE_ROWS = 240, ROSTER_PROFILE_COLS = 48;

    /** Grey-level map of the portrait area (x .05–.95, y .18–.95), 240 bands × 48 cells; null without
     * a frame or for a flat image (nothing to align). */
    static float[] rosterProfile(Bitmap bm) {
        if (bm == null) return null;
        int w = bm.getWidth(), h = bm.getHeight();
        int x0 = Math.round(w * .05f), x1 = Math.round(w * .95f), y0 = Math.round(h * .18f), y1 = Math.round(h * .95f);
        int rw = x1 - x0, rh = y1 - y0;
        if (rw < ROSTER_PROFILE_COLS || rh < ROSTER_PROFILE_ROWS) return null;
        int[] row = new int[rw];
        float[] sum = new float[ROSTER_PROFILE_ROWS * ROSTER_PROFILE_COLS];
        int[] count = new int[sum.length];
        for (int y = 0; y < rh; y++) {
            bm.getPixels(row, 0, rw, x0, y0 + y, rw, 1);
            int r = y * ROSTER_PROFILE_ROWS / rh;
            for (int x = 0; x < rw; x++) {
                int c = row[x], k = r * ROSTER_PROFILE_COLS + x * ROSTER_PROFILE_COLS / rw;
                sum[k] += (((c >> 16) & 255) * 299 + ((c >> 8) & 255) * 587 + (c & 255) * 114) / 1000f;
                count[k]++;
            }
        }
        double mean = 0, var = 0;
        for (int i = 0; i < sum.length; i++) { sum[i] /= Math.max(1, count[i]); mean += sum[i]; }
        mean /= sum.length;
        for (float v : sum) var += (v - mean) * (v - mean);
        return Math.sqrt(var / sum.length) < 12 ? null : sum;
    }

    /** Best vertical alignment of two profiles: {shift in bands (content of b is s bands higher), mean |diff|}. */
    static float[] profileShift(float[] a, float[] b) {
        int rows = ROSTER_PROFILE_ROWS, cols = ROSTER_PROFILE_COLS, limit = rows * 6 / 10;
        float bestShift = 0, best = Float.MAX_VALUE;
        for (int s = -limit; s <= limit; s++) {
            int from = Math.max(0, -s), to = Math.min(rows, rows - s);
            if (to - from < rows * 35 / 100) continue;
            double d = 0;
            for (int r = from; r < to; r++) {
                int ia = (r + s) * cols, ib = r * cols;
                for (int c = 0; c < cols; c++) d += Math.abs(a[ia + c] - b[ib + c]);
            }
            float m = (float) (d / ((to - from) * cols));
            if (m < best) { best = m; bestShift = s; }
        }
        return new float[]{bestShift, best};
    }

    /** The list did not move: the frames align best at 0 ±1 band (≤ .0032 of the height) and match
     * closely there. A scroll of the smallest real step (.2 of the height) aligns 60+ bands away. */
    static boolean profilesStill(float[] a, float[] b) {
        if (a == null || b == null) return false;
        float[] m = profileShift(a, b);
        return Math.abs(m[0]) <= 1 && m[1] <= 9f;
    }

    /** At least 4 and at least 60% of the uniquely matched heroes appear again, each in its column. */
    static boolean sameRosterHeroes(List<HeroIdCnn.GridDetection> before, List<HeroIdCnn.GridDetection> after) {
        if (before == null || after == null || before.isEmpty() || after.isEmpty()) return false;
        int matched = 0;
        for (HeroIdCnn.GridDetection a : before) {
            int countBefore = 0, countAfter = 0;
            HeroIdCnn.GridDetection match = null;
            for (HeroIdCnn.GridDetection b : before)
                if (b.match.classIdx == a.match.classIdx) countBefore++;
            for (HeroIdCnn.GridDetection b : after)
                if (b.match.classIdx == a.match.classIdx) { countAfter++; match = b; }
            if (countBefore != 1 || countAfter != 1) continue;
            if (match.col != a.col) return false;
            matched++;
        }
        return matched >= 4 && matched * 10 >= 6 * Math.min(before.size(), after.size());
    }

    /** No movement between two grids: at least 4 and at least 60% of the uniquely matched heroes
     * (same class, same column, unique in both frames) found again, every one within .025. */
    static boolean rosterStill(List<HeroIdCnn.GridDetection> before, List<HeroIdCnn.GridDetection> after) {
        if (before == null || after == null || before.isEmpty() || after.isEmpty()) return false;
        int matched = 0;
        for (HeroIdCnn.GridDetection a : before) {
            int countBefore = 0, countAfter = 0;
            HeroIdCnn.GridDetection match = null;
            for (HeroIdCnn.GridDetection b : before)
                if (b.match.classIdx == a.match.classIdx) countBefore++;
            for (HeroIdCnn.GridDetection b : after)
                if (b.match.classIdx == a.match.classIdx) { countAfter++; match = b; }
            if (countBefore != 1 || countAfter != 1) continue;
            if (match.col != a.col || Math.abs(match.tapY - a.tapY) >= .025f) return false;
            matched++;
        }
        return matched >= 4 && matched * 10 >= 6 * Math.min(before.size(), after.size());
    }

    /** Direction from two independently matched portraits; a changed detection
     * signature alone may be detector jitter or motion in the wrong direction. */
    static int rosterMotion(List<HeroIdCnn.GridDetection> before, List<HeroIdCnn.GridDetection> after) {
        if (before == null || after == null) return 0;
        int up = 0, down = 0;
        for (HeroIdCnn.GridDetection a : before) {
            int countBefore = 0, countAfter = 0;
            HeroIdCnn.GridDetection match = null;
            for (HeroIdCnn.GridDetection b : before)
                if (b.match.classIdx == a.match.classIdx) countBefore++;
            for (HeroIdCnn.GridDetection b : after)
                if (b.match.classIdx == a.match.classIdx) { countAfter++; match = b; }
            if (countBefore != 1 || countAfter != 1 || match.col != a.col) continue;
            float delta = match.tapY - a.tapY;
            if (delta >= .025f) down++;
            else if (delta <= -.025f) up++;
        }
        if (down >= 2 && up == 0) return 1;
        if (up >= 2 && down == 0) return -1;
        return 0;
    }

    private PlannedAction rejectStatRead(SceneUiCnn.SceneResult sr, String seen, String reason) {
        // Only explicitly classified stat-reading failures enter this path. Never
        // convert generic STOPs, identity conflicts, danger vetoes or game errors.
        if (curHeroCode == null || curHeroNameRu == null || !enteredThroughRoster)
            return PlannedAction.stop(seen, reason);
        try {
            statReadDiagnostic = new JSONObject().put("schema",1).put("kind", "hero_stat_read_error")
                .put("error_number",statReadErrorCount+1).put("at_ms",System.currentTimeMillis())
                .put("hero_code",curHeroCode).put("hero_id",curHeroId).put("name",curHeroNameRu)
                .put("phase",subPhase.name()).put("reason",reason).put("source",skillFrameSource)
                .put("scene",sr.scene).put("confidence",sr.sceneConfidence).put("model_input",sceneInputTrace)
                .put("flags",new JSONArray(sr.flagProbs)).put("scene_probabilities",new JSONArray(sr.sceneProbs))
                .put("stat_index",statPopupIndex)
                .put("chart_scroll_count",chartScrollCount).put("database_write",false)
                .put("observations",curHeroObs == null ? new JSONObject() : new JSONObject(curHeroObs.toString()));
        } catch (JSONException e) { throw new IllegalStateException("Не удалось зафиксировать ошибку характеристик",e); }
        statReadErrorCount++;
        statReadRejected=true;
        // A failed summary never passed the existing locked-preview stats check.
        // Do not let unreadable numbers become permission to skip an unowned boundary.
        statSkipNeedsOwnershipProof=subPhase==HeroSubPhase.SUMMARY_AND_ID;
        curHeroObs=null; // Report-only snapshot above must never become a hero record.
        statSkipLastSource=skillFrameSource;
        statSkipRecoveryAttempts=0;
        subPhase=HeroSubPhase.STAT_READ_SKIP_RECOVERY;
        return PlannedAction.waitSettle(seen,"Ошибка чтения характеристик героя «"+curHeroNameRu
            +"»: "+reason+". Данные героя отклонены; фиксирую отчёт и жду свежий кадр для безопасного пропуска");
    }

    private PlannedAction recoverAfterStatReadFailure(Bitmap bm, SceneUiCnn.SceneResult sr, String seen, String source) {
        if (!statReadRejected || curHeroCode==null)
            return PlannedAction.stop(seen,"Нет контекста отклонённого героя — продолжение запрещено");
        if (++statSkipRecoveryAttempts > 6)
            return PlannedAction.stop(seen,"Не удалось безопасно пропустить героя после ошибки характеристик — стоп без записи");
        if (source==null || source.trim().isEmpty() || source.equals(statSkipLastSource))
            return PlannedAction.waitSettle(seen,"Для пропуска героя нужен новый независимый кадр");
        statSkipLastSource=source;
        if (sr.helperOverlayDetected || sr.flag("overlay_system_or_helper")>=.55f
                || sr.flag("overlay_top_banner")>=.55f || RuTextOcrCnn.hasTopBannerOcclusion(bm))
            return PlannedAction.waitSettle(seen,"Жду исчезновения перекрытия перед пропуском героя");
        if (("HERO_STATS_DIALOG".equals(sr.scene) || "STAT_POPUP".equals(sr.scene)) && sr.sceneConfidence>=.75f)
            return PlannedAction.back(seen,"Чтение характеристик отклонено; закрываю подтверждённое окно перед пропуском героя",
                "Системное «Назад» (ошибка чтения характеристик)");
        if (!"HERO_CARD_STATS".equals(sr.scene) || sr.sceneConfidence<.90f
                || HeroScreen.loadingPortrait(bm))
            return PlannedAction.stop(seen,"После ошибки чтения не подтверждена безопасная карточка героя — стоп без записи");
        HeroIdCnn.HeroMatch portrait=heroCnn.identifyPersonalCard(bm);
        RuTextOcrCnn.HeroNameRead name=ocrCnn.readHeroName(bm);
        boolean conflict=portrait.classIdx>0 && name.heroClassIdx>0 && portrait.classIdx!=name.heroClassIdx;
        boolean samePortrait=portrait.classIdx>0 && portrait.confidence>=.92f
            && curHeroCode.equals(HeroIdCnn.HERO_CODES[portrait.classIdx]);
        boolean sameName=name.heroClassIdx>0 && name.confidence>=.92f && !name.occludedByBanner
            && curHeroCode.equals(HeroIdCnn.HERO_CODES[name.heroClassIdx]);
        if (conflict || name.occludedByBanner || (!samePortrait && !sameName))
            return PlannedAction.stop(seen,"Личность пропускаемого героя не подтверждена — стоп без записи");
        JSONObject ownedSnapshot=verifiedEquipCache==null ? null : verifiedEquipCache.getVerifiedHeroSnapshot(curHeroCode);
        boolean knownOwned=ownedSnapshot!=null && ownedSnapshot.optBoolean("inspection_complete",false)
            && curHeroCode.equals(ownedSnapshot.optString("hero_code"));
        if (statSkipNeedsOwnershipProof && !knownOwned && !hasEquippedBadgeOnCard(bm,sr))
            return PlannedAction.stop(seen,"После ошибки сводных чисел принадлежность героя не подтверждена — границу закрытых героев не пропускаю");
        float[] next=HeroScreen.nextButton(bm);
        if (next==null) return PlannedAction.stop(seen,"Не найдена правая стрелка следующего героя — слепой пропуск запрещён");
        PlannedAction plan=safeTap(sr,next[0],next[1],seen,
            "Герой «"+curHeroNameRu+"» пропущен из-за ошибки характеристик; данные в базу не записаны",
            "Стрелка следующего героя «>»");
        if (ACT_TAP.equals(plan.kind)) {
            statReadSkippedHeroCodes.add(curHeroCode);
            visitedHeroCodes.add(curHeroCode); // Attempted, not successfully saved; prevents cycles.
            lastFinishedHeroCode=curHeroCode;
            resetHeroState();
        }
        return plan; // No completedHeroRecord, no equipment/hero cache writes.
    }

    private PlannedAction stepHeroInspection(Bitmap bm, SceneUiCnn.SceneResult sr, String seen, String sourceRef) {
        switch (subPhase) {
            case SUMMARY_AND_ID:
                return handleSummaryAndIdentity(bm, sr, seen);

            case STAT_POPUPS:
                return handleStatPopups(bm, sr, seen);

            case STATS_CHART_OPEN: {
                if (!"HERO_CARD_STATS".equals(sr.scene)) {
                    return ensureHeroStatsTab(bm, sr, seen);
                }
                SceneUiCnn.UiBox chart = sr.box("stats_chart_button", 0.30f);
                boolean is169 = (bm.getWidth() / (float) bm.getHeight()) > 0.51f;
                // Отсекаем ложные срабатывания верхнего статус-бара Android на вытянутых экранах 20:9 (y=0.032 вместо 0.081)
                boolean chartBoxValid = chart != null
                    && chart.cx >= 0.86f && chart.cx <= 0.985f
                    && (is169 ? (chart.cy >= 0.012f && chart.cy <= 0.062f)
                              : (chart.cy >= 0.056f && chart.cy <= 0.118f));
                float tx = chartBoxValid ? chart.cx : (is169 ? 0.934f : 0.936f);
                float ty = chartBoxValid ? chart.cy : (is169 ? 0.034f : 0.081f);
                chartScrollCount = 0;
                chartOpenWaitRetries = 0;
                chartToastWaitRetries = 0;
                chartCloseRetries = 0;
                lastChartTapX = tx;
                lastChartTapY = ty;
                chartScrollDown = true;
                chartRewoundFromMiddle = false;
                prevChartBottomFp = null;
                if (curHeroObs != null) {
                    try {
                        curHeroObs.put("chart_pages", new JSONArray());
                    } catch (JSONException ignored) {
                    }
                }
                subPhase = HeroSubPhase.STATS_CHART_SCROLL;
                return safeTap(sr, tx, ty, seen, "Шаг 6: открываю полную диаграмму характеристик (иконка диаграммы)", "Кнопка диаграммы параметров");
            }

            case STATS_CHART_SCROLL: {
                if (!"HERO_STATS_DIALOG".equals(sr.scene)) {
                    // Reopen ONCE only on the same positively identified, clean card.
                    // Discard partial chart evidence; restarting is not accepting missing rows.
                    if (chartScrollCount > 0 && "HERO_CARD_STATS".equals(sr.scene)
                            && chartRecoveryAttempts == 0 && sr.sceneConfidence >= .90f
                            && !sr.helperOverlayDetected && !RuTextOcrCnn.hasTopBannerOcclusion(bm)) {
                        RuTextOcrCnn.HeroNameRead identity = ocrCnn.readHeroName(bm);
                        if (curHeroNameRu != null && curHeroNameRu.equals(identity.matchedHeroRu)
                                && !identity.occludedByBanner) {
                            chartRecoveryAttempts++;
                            if (curHeroObs != null) {
                                curHeroObs.remove("chart_sections");curHeroObs.remove("chart_pages");
                                curHeroObs.remove("chart_section_pages");
                                curHeroObs.remove("chart_top_lines");curHeroObs.remove("chart_bottom_lines");
                                try {curHeroObs.put("chart_restarts",chartRecoveryAttempts);}
                                catch(JSONException ignored) {}
                            }
                            lastChartClosedAtBottom = null;
                            subPhase = HeroSubPhase.STATS_CHART_OPEN;
                            return PlannedAction.waitSettle(seen,
                                "Диаграмма исчезла; тот же герой подтверждён — один повтор полного чтения");
                        }
                    }
                    if (chartScrollCount == 0 && prevChartBottomFp == null
                            && "HERO_CARD_STATS".equals(sr.scene) && chartOpenWaitRetries < 3) {
                        chartOpenWaitRetries++;
                        if (chartOpenWaitRetries <= 2) {
                            return PlannedAction.waitSettle(seen,
                                "Шаг 6: жду открытия окна диаграммы характеристик (" + chartOpenWaitRetries + "/2)");
                        }
                        if (lastChartTapX > 0f && lastChartTapY > 0f) {
                            return safeTap(sr, lastChartTapX, lastChartTapY, seen,
                                "Шаг 6: диаграмма характеристик ещё не открылась — повторяю нажатие на иконку диаграммы",
                                "Кнопка диаграммы параметров");
                        }
                    }
                    return rejectStatRead(sr, seen, "Ожидалось окно диаграммы характеристик HERO_STATS_DIALOG, получено " + sr.scene);
                }
                chartOpenWaitRetries = 0;

                // Если поверх открытой диаграммы проплывает полупрозрачный тост сундука альянса —
                // даём до 2 коротких ожиданий для чистого OCR без остановки маршрута.
                if (isChartToastOccluded(bm) && chartToastWaitRetries < 2) {
                    chartToastWaitRetries++;
                    return PlannedAction.waitSettle(seen,
                        "Шаг 6: всплывающее уведомление альянса перекрывает строки диаграммы — жду исчезновения ("
                        + chartToastWaitRetries + "/2)");
                }
                chartToastWaitRetries = 0;

                if (prevChartBottomFp == null && chartScrollCount == 0) {
                    // Игра запоминает последнюю позицию прокрутки диаграммы между героями!
                    // Если виден заголовок «Базовые характеристики» вверху — идём сверху вниз, иначе снизу вверх.
                    chartScrollDown = isChartAtVeryTop(bm);
                    if (curHeroObs != null) {
                        try {
                            curHeroObs.put("chart_scroll_direction", chartScrollDown ? "top_to_bottom" : "bottom_to_top");
                        } catch (JSONException ignored) {
                        }
                    }
                }

                float[] curFp = computeChartViewportFingerprint(bm);
                if (prevChartBottomFp != null) {
                    float diff = meanAbsDiff(curFp, prevChartBottomFp);
                    if (diff < 2.3f || chartScrollCount >= MAX_CHART_SCROLLS) {
                        // Подъём оказался коротким — диаграмма открылась не снизу, и после подъёма к «Базовые
                        // характеристики» её нужно пройти целиком сверху вниз:
                        //  * первый герой (< 5 шагов): игрок мог оставить диаграмму посередине;
                        //  * любой герой (<= 2 шагов): первый кадр был ещё полупрозрачным кадром анимации открытия,
                        //    верх на нём не распознан, и диаграмма, открытая сверху, «читалась снизу» (находка 39,
                        //    «Гренвальд» 878127de, шаги 31–33). От настоящего низа до верха — не меньше 4 шагов.
                        boolean shortClimb = lastChartClosedAtBottom == null ? chartScrollCount < 5 : chartScrollCount <= 2;
                        if (!chartScrollDown && !chartRewoundFromMiddle && shortClimb) {
                            chartRewoundFromMiddle = true;
                            chartScrollDown = true;
                            chartScrollCount = 0;
                            JSONArray topRows = readChartPageRowsInverted(bm);
                            JSONArray topStruct = readChartPageStructured(bm);
                            if (curHeroObs != null) {
                                try {
                                    JSONArray freshPages = new JSONArray();
                                    freshPages.put(topRows);
                                    curHeroObs.put("chart_pages", freshPages);
                                    JSONArray freshStruct = new JSONArray();
                                    freshStruct.put(topStruct);
                                    curHeroObs.put("chart_section_pages", freshStruct);
                                    curHeroObs.put("chart_top_lines", topRows);
                                    curHeroObs.put("chart_scroll_direction", "rewound_top_to_bottom");
                                } catch (JSONException ignored) {
                                }
                            }
                            prevChartBottomFp = curFp;
                            chartScrollCount = 1;
                            return PlannedAction.swipe(0.50f, 0.68f, 0.50f, 0.34f, 520L, seen,
                                "Шаг 6: диаграмма доведена до самого верха из средней позиции; теперь плавно читаю целиком сверху вниз (1)",
                                "Таблица параметров (прокрутка вниз 1)");
                        }

                        JSONArray endRows = readChartPageRowsInverted(bm);
                        JSONArray endStruct = readChartPageStructured(bm);
                        JSONArray mergedChart = null;
                        if (curHeroObs != null) {
                            try {
                                curHeroObs.put(chartScrollDown ? "chart_bottom_lines" : "chart_top_lines", endRows);
                                if (diff >= 2.3f) {
                                    JSONArray cp = curHeroObs.optJSONArray("chart_pages");
                                    if (cp != null) cp.put(endRows);
                                }
                                JSONArray sp = curHeroObs.optJSONArray("chart_section_pages");
                                if (sp != null && endStruct.length() > 0) sp.put(endStruct);
                                JSONArray spAll = curHeroObs.optJSONArray("chart_section_pages");
                                if (spAll != null) {
                                    mergedChart = mergeChartSectionPagesForClass(spAll, chartScrollDown, heroClassGenitiveRu(curHeroNameRu));
                                    curHeroObs.put("chart_sections", cleanChartSectionsForOutput(mergedChart));
                                    curHeroObs.remove("chart_section_pages");
                                }
                            } catch (JSONException ignored) {
                            }
                        }
                        String desyncReason = populateVerifiedStatPopupsFromChart(mergedChart, seen);
                        if (desyncReason != null) {
                            curHeroObs = null;
                            return PlannedAction.stop(seen, desyncReason);
                        }
                        SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
                        if (closeX == null) {
                            return rejectStatRead(sr, seen, "Не найдена кнопка «✕» закрытия диаграммы характеристик — слепое нажатие запрещено");
                        }
                        lastChartClosedAtBottom = Boolean.valueOf(chartScrollDown);
                        prevChartBottomFp = null;
                        chartCloseRetries = 0;
                        boolean needPopupFallback = !allStatPopupsDone();
                        subPhase = needPopupFallback ? HeroSubPhase.STAT_POPUPS : HeroSubPhase.EXCL_WEAPON_OPEN;
                        String dirRu = chartScrollDown ? "сверху вниз до самого конца" : "снизу вверх до самого начала";
                        String popSummary = needPopupFallback
                            ? " (часть базовых сумм дочитаю точечно)"
                            : " (все 4 базовых показателя и проценты сверены из диаграммы без лишних кликов)";
                        return safeTap(sr, closeX.cx, closeX.cy, seen,
                            "Шаг 5: диаграмма характеристик прокручена " + dirRu + " (шагов: " + chartScrollCount + ")" + popSummary + "; закрываю кнопкой «✕»",
                            "Кнопка «✕» таблицы параметров");
                    }
                }

                JSONArray pageRows = readChartPageRowsInverted(bm);
                JSONArray pageStruct = readChartPageStructured(bm);
                if (curHeroObs != null) {
                    try {
                        if (chartScrollCount == 0) {
                            curHeroObs.put(chartScrollDown ? "chart_top_lines" : "chart_bottom_lines", pageRows);
                        }
                        JSONArray pages = curHeroObs.optJSONArray("chart_pages");
                        if (pages == null) {
                            pages = new JSONArray();
                            curHeroObs.put("chart_pages", pages);
                        }
                        pages.put(pageRows);
                        JSONArray spages = curHeroObs.optJSONArray("chart_section_pages");
                        if (spages == null) {
                            spages = new JSONArray();
                            curHeroObs.put("chart_section_pages", spages);
                        }
                        spages.put(pageStruct);
                    } catch (JSONException ignored) {
                    }
                }
                prevChartBottomFp = curFp;
                chartScrollCount++;
                if (chartScrollDown) {
                    // На первых двух шагах от верха идут длинные 9-строчные блоки «Атака/Здоровье/Защита» —
                    // делаем более короткий сдвиг с перекрытием >50%, чтобы не срезать шапки и строки на стыке.
                    float sy0 = (chartScrollCount <= 2) ? 0.64f : 0.67f;
                    float sy1 = (chartScrollCount <= 2) ? 0.39f : 0.35f;
                    long dur = (chartScrollCount <= 2) ? 600L : 540L;
                    return PlannedAction.swipe(0.50f, sy0, 0.50f, sy1, dur, seen,
                        "Шаг 5: страница " + chartScrollCount + " диаграммы характеристик прочитана; плавно прокручиваю вниз с перекрытием",
                        "Таблица параметров (прокрутка вниз " + chartScrollCount + ")");
                } else {
                    return PlannedAction.swipe(0.50f, 0.36f, 0.50f, 0.65f, 560L, seen,
                        "Шаг 5: страница " + chartScrollCount + " диаграммы прочитана (открылась снизу); плавно прокручиваю вверх с перекрытием",
                        "Таблица параметров (прокрутка вверх " + chartScrollCount + ")");
                }
            }

            case STATS_CHART_CLOSE: {
                if (!"HERO_STATS_DIALOG".equals(sr.scene)) {
                    return rejectStatRead(sr, seen, "Потеряно окно таблицы параметров при чтении нижней части");
                }
                JSONArray bottomRows = readChartPageRowsInverted(bm);
                if (curHeroObs != null) {
                    try {
                        curHeroObs.put("chart_bottom_lines", bottomRows);
                    } catch (JSONException ignored) {
                    }
                }
                SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
                if (closeX == null) {
                    return rejectStatRead(sr, seen, "Не найдена кнопка «✕» закрытия таблицы параметров — слепое нажатие запрещено");
                }
                chartCloseRetries = 0;
                subPhase = HeroSubPhase.EXCL_WEAPON_OPEN;
                return safeTap(sr, closeX.cx, closeX.cy, seen, "Шаг 6: закрываю таблицу параметров кнопкой «✕»", "Кнопка «✕» таблицы параметров");
            }

            case EXCL_WEAPON_OPEN: {
                if ("HERO_STATS_DIALOG".equals(sr.scene) && chartCloseRetries < 2) {
                    chartCloseRetries++;
                    if (chartCloseRetries == 1) {
                        return PlannedAction.waitSettle(seen,
                            "Шаг 6: жду закрытия окна диаграммы характеристик (1/2)");
                    }
                    SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
                    if (closeX != null) {
                        return safeTap(sr, closeX.cx, closeX.cy, seen,
                            "Шаг 6: диаграмма характеристик ещё открыта — повторяю нажатие «✕» (2/2)",
                            "Повтор «✕» таблицы параметров");
                    }
                    return PlannedAction.back(seen,
                        "Шаг 6: закрываю окно диаграммы характеристик системным «Назад» (2/2)",
                        "Системное «Назад» (таблица параметров)");
                }
                if ("STAT_POPUP".equals(sr.scene) && unexpectedPopupDismissRetries < 2) {
                    unexpectedPopupDismissRetries++;
                    return dismissUnexpectedStatPopup(sr, seen, "Шаг 6: после закрытия таблицы параметров осталась подсказка стата");
                }
                if (!"HERO_CARD_STATS".equals(sr.scene)) {
                    return PlannedAction.stop(seen, "После закрытия таблицы параметров карточка героя не вернулась в HERO_CARD_STATS (" + sr.scene + ") — стоп");
                }
                chartCloseRetries = 0;
                unexpectedPopupDismissRetries = 0;
                float[] excl = locateExclusiveWeaponSlot(bm);
                if ("UR".equals(curHeroRarity) && excl == null && curHeroHasExclWeapon) {
                    // Слот был виден при входе на карточку, а сейчас нет: его закрывает уведомление
                    // («Получен сундук…» поверх слота Даскала) или анимация. Отсутствие не записываю.
                    if (++exclSlotRecheckWaits <= 2) return PlannedAction.waitSettle(seen,
                        "Шаг 7: слот эксклюзивного оружия был на карточке, сейчас не виден (перекрыт?) — жду новый кадр ("
                            + exclSlotRecheckWaits + "/2)");
                    return PlannedAction.stop(seen,
                        "Шаг 7: слот эксклюзивного оружия виден не на всех кадрах карточки — стоп без записи героя");
                }
                exclSlotRecheckWaits = 0;
                if ("UR".equals(curHeroRarity) && excl == null) {
                    // Отсутствие подтверждено двумя разными снимками: при входе на карточку и сейчас.
                    putExclusiveWeaponStatus(false, "two_card_captures_no_slot");
                }
                if (excl != null && "UR".equals(curHeroRarity)) {
                    if (!curHeroHasExclWeapon) {
                        // На первом кадре слот был закрыт, теперь виден: оружие есть (важно для 5-го навыка и кэша).
                        curHeroHasExclWeapon = true;
                        curHeroExclWeaponSig = VerifiedEquipmentCache.computeSlotIconSignature(bm, excl[0], excl[1], excl[2], excl[3]);
                    }
                    exclWeaponOpenWaitRetries = 0;
                    subPhase = HeroSubPhase.EXCL_WEAPON_READ_CLOSE;
                    float tx = 0.5f * (excl[0] + excl[2]);
                    float ty = 0.5f * (excl[1] + excl[3]);
                    return safeTap(sr, tx, ty, seen, "Шаг 7: обнаружен центральный слот эксклюзивного оружия UR — открываю осмотр", "Слот эксклюзивного оружия");
                }
                subPhase = HeroSubPhase.EQUIP_SLOTS;
                return handleEquipmentSlots(bm, sr, seen, sourceRef);
            }

            case EXCL_WEAPON_READ_CLOSE: {
                if (!"EXCLUSIVE_WEAPON_DIALOG".equals(sr.scene)) {
                    if ("HERO_CARD_STATS".equals(sr.scene) && exclWeaponOpenWaitRetries < 2) {
                        exclWeaponOpenWaitRetries++;
                        return PlannedAction.waitSettle(seen,
                            "Шаг 7: жду появления окна эксклюзивного оружия (" + exclWeaponOpenWaitRetries + "/2)");
                    }
                    return PlannedAction.stop(seen, "Ожидалось окно EXCLUSIVE_WEAPON_DIALOG, получено " + sr.scene + " — стоп");
                }
                exclWeaponOpenWaitRetries = 0;
                readDialogLinesInto(bm, "exclusive_weapon_lines", 0.42f, 0.72f, 4);
                putExclusiveWeaponStatus(true, "dialog_read");
                SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
                if (closeX == null) {
                    return PlannedAction.stop(seen, "Не найдена кнопка «✕» окна эксклюзивного оружия — стоп");
                }
                exclWeaponCloseRetries = 0;
                subPhase = HeroSubPhase.EXCL_WEAPON_CLOSE_VERIFY;
                return safeTap(sr, closeX.cx, closeX.cy, seen, "Шаг 7: эксклюзивное оружие прочитано (без нажатия кнопок трат); закрываю окно «✕»", "Кнопка «✕» эксклюзивного оружия");
            }

            case EXCL_WEAPON_CLOSE_VERIFY: {
                if ("EXCLUSIVE_WEAPON_DIALOG".equals(sr.scene) && exclWeaponCloseRetries < 2) {
                    exclWeaponCloseRetries++;
                    if (exclWeaponCloseRetries == 1) {
                        SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
                        if (closeX != null) {
                            return safeTap(sr, closeX.cx, closeX.cy, seen,
                                "Шаг 7: окно эксклюзивного оружия ещё открыто — повторяю нажатие «✕» (1/2)",
                                "Повтор «✕» эксклюзивного оружия");
                        }
                    }
                    return PlannedAction.back(seen,
                        "Шаг 7: закрываю окно эксклюзивного оружия системным действием «Назад» (" + exclWeaponCloseRetries + "/2)",
                        "Системное «Назад» (эксклюзивное оружие)");
                }
                if ("STAT_POPUP".equals(sr.scene) && unexpectedPopupDismissRetries < 2) {
                    unexpectedPopupDismissRetries++;
                    return dismissUnexpectedStatPopup(sr, seen, "Шаг 7: после закрытия эксклюзивного оружия открыта подсказка стата");
                }
                if (!"HERO_CARD_STATS".equals(sr.scene)) {
                    return PlannedAction.stop(seen, "После закрытия эксклюзивного оружия экран не вернулся на HERO_CARD_STATS (" + sr.scene + ") — стоп");
                }
                exclWeaponCloseRetries = 0;
                unexpectedPopupDismissRetries = 0;
                subPhase = HeroSubPhase.EQUIP_SLOTS;
                return handleEquipmentSlots(bm, sr, seen, sourceRef);
            }

            case EQUIP_SLOTS:
                return handleEquipmentSlots(bm, sr, seen, sourceRef);

            case EQUIP_DIALOG_UPGRADE_READ:
                return handleEquipUpgradeRead(bm, sr, seen, sourceRef);

            case EQUIP_DIALOG_BASE_INFO_OPEN:
                return handleEquipBaseInfoReadAndClose(bm, sr, seen);

            case EQUIP_DIALOG_BASE_INFO_CLOSE:
                return handleEquipAfterBaseInfoClosed(bm, sr, seen);

            case EQUIP_DIALOG_PROMOTE_TAB:
                return handleEquipPromoteReadAndClose(bm, sr, seen);

            case EQUIP_DIALOG_CLOSE: {
                if ("EQUIPMENT_DIALOG".equals(sr.scene) && equipDialogCloseRetries < 2) {
                    equipDialogCloseRetries++;
                    if (equipDialogCloseRetries == 1) {
                        SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
                        if (closeX != null) {
                            return safeTap(sr, closeX.cx, closeX.cy, seen,
                                "Шаг 8: окно снаряжения ещё закрывается — повторяю нажатие «✕» (1/2)",
                                "Повтор «✕» окна снаряжения");
                        }
                    }
                    return PlannedAction.back(seen,
                        "Шаг 8: закрываю окно снаряжения системным действием «Назад» (" + equipDialogCloseRetries + "/2)",
                        "Системное «Назад» (снаряжение)");
                }
                if ("STAT_POPUP".equals(sr.scene) && unexpectedPopupDismissRetries < 2) {
                    unexpectedPopupDismissRetries++;
                    return dismissUnexpectedStatPopup(sr, seen, "Шаг 8: после закрытия окна снаряжения открыта подсказка стата");
                }
                if (!"HERO_CARD_STATS".equals(sr.scene)) {
                    return PlannedAction.stop(seen, "После закрытия окна снаряжения не вернулись на HERO_CARD_STATS — стоп");
                }
                equipDialogCloseRetries = 0;
                unexpectedPopupDismissRetries = 0;
                commitCurrentSlotToVerifiedCache();
                if (curHeroSlotDone != null && equipSlotIndex >= 0 && equipSlotIndex < 4) {
                    curHeroSlotDone[equipSlotIndex] = true;
                }
                subPhase = HeroSubPhase.EQUIP_SLOTS;
                return handleEquipmentSlots(bm, sr, seen, sourceRef);
            }

            case HERO_SUBTABS:
                return handleHeroSubTabs(bm, sr, seen);

            case NEXT_HERO:
                return handleAdvanceNextHero(bm, sr, seen);

            default:
                return PlannedAction.stop(seen, "Неизвестная подфаза маршрута — стоп");
        }
    }

    private PlannedAction handleSummaryAndIdentity(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        // Находка 39 (a82895dc, 13.12): окно снаряжения/оружия/диаграммы поверх карточки на этом шаге
        // открыто не нами (запоздалый тап по плитке списка попал в слот). Закрываем только «✕» или «Назад»;
        // кнопки окна («Экипировать», «Заменить», «Снять», «Удалить») не нажимаются никогда.
        if ("EQUIPMENT_DIALOG".equals(sr.scene) || "EXCLUSIVE_WEAPON_DIALOG".equals(sr.scene)
                || "HERO_STATS_DIALOG".equals(sr.scene)) {
            if (++summaryDialogCloseRetries > 2) {
                return PlannedAction.stop(seen, "Окно " + sr.scene + " поверх карточки не закрылось — стоп");
            }
            SceneUiCnn.UiBox closeX = summaryDialogCloseRetries == 1 ? sr.box("dialog_close_x", 0.30f) : null;
            if (closeX != null) {
                return safeTap(sr, closeX.cx, closeX.cy, seen,
                    "Шаг 4: поверх карточки открылось окно " + sr.scene + " (запоздалое нажатие) — закрываю «✕», ничего в нём не меняя",
                    "Кнопка закрытия «✕»");
            }
            return PlannedAction.back(seen,
                "Шаг 4: закрываю случайно открытое окно " + sr.scene + " системным «Назад» (" + summaryDialogCloseRetries + "/2)",
                "Системное «Назад»");
        }
        if (firstHeroRetryTapped && sr.scene.startsWith("HERO_CARD_")) {
            // Карточка открылась после повторного тапа: один устоявшийся кадр, чтобы увидеть окно,
            // которое мог открыть этот тап, прежде чем нажимать что-либо на карточке.
            firstHeroRetryTapped = false;
            return PlannedAction.waitSettle(seen,
                "Шаг 4: карточка открылась после повторного нажатия — жду устоявшийся кадр перед действиями");
        }
        if ("STAT_POPUP".equals(sr.scene) && unexpectedPopupDismissRetries < 2) {
            unexpectedPopupDismissRetries++;
            return dismissUnexpectedStatPopup(sr, seen, "Шаг 4: закрываю случайную подсказку стата перед чтением карточки");
        }
        if (sr.scene.startsWith("HERO_CARD_") && !"HERO_CARD_STATS".equals(sr.scene)) {
            firstHeroOpenRetries = 0;
            unexpectedPopupDismissRetries = 0;
            return ensureHeroStatsTab(bm, sr, seen);
        }
        if (!"HERO_CARD_STATS".equals(sr.scene)) {
            // В BlueStacks при холодном переходе CITY -> HERO_LIST -> первый герой 3D-карточка может
            // загружаться дольше 1.2с либо первое касание попадает в конец анимации появления списка.
            if ("HERO_LIST".equals(sr.scene) && visitedHeroCodes.isEmpty()
                    && lastFinishedHeroCode == null && curHeroCode == null && firstHeroOpenRetries < 3) {
                firstHeroOpenRetries++;
                if (firstHeroOpenRetries == 1 || firstHeroOpenRetries == 3) {
                    return PlannedAction.waitSettle(seen,
                        "Шаг 3: жду открытия карточки первого героя из списка (" + firstHeroOpenRetries + "/3)");
                }
                List<HeroIdCnn.GridDetection> grid = heroCnn.scanHeroListGrid(bm, 0.78f);
                if (!grid.isEmpty()) {
                    HeroIdCnn.GridDetection topHero = grid.get(0);
                    firstHeroRetryTapped = true;
                    return safeTap(
                        sr, topHero.tapX, topHero.tapY, seen,
                        "Шаг 3: список героев ещё на экране — повторяю открытие первого героя («"
                            + topHero.match.nameRu + "»)",
                        "Карточка первого героя «" + topHero.match.nameRu + "»"
                    );
                }
            }
            return PlannedAction.stop(seen, "Ожидалась карточка характеристик героя HERO_CARD_STATS, получено " + sr.scene + " — стоп");
        }
        firstHeroOpenRetries = 0;
        unexpectedPopupDismissRetries = 0;
        summaryDialogCloseRetries = 0;

        // A scene label does not prove that the character texture has loaded.
        // Never turn a placeholder's confident classifier output into an identity.
        if(HeroScreen.loadingPortrait(bm)) {
            if(++portraitLoadRetries<=3)return PlannedAction.waitSettle(seen,
                "Жду загрузки изображения героя ("+portraitLoadRetries+"/3): виден силуэт-заглушка; запись запрещена");
            return PlannedAction.stop(seen,"Изображение героя не загрузилось после ожидания — стоп без записи");
        }
        portraitLoadRetries=0;
        HeroIdCnn.HeroMatch pm = heroCnn.identifyPersonalCard(bm);
        RuTextOcrCnn.HeroNameRead nr = ocrCnn.readHeroName(bm);

        int resolvedIdx = 0;
        if (nr.occludedByBanner || sr.flag("overlay_top_banner") >= 0.55f) {
            // Баннер перекрыл шапку — имя НЕ угадываем по OCR, опираемся только на высокоуверенный портрет!
            if (pm.classIdx > 0 && pm.confidence >= 0.90f) {
                resolvedIdx = pm.classIdx;
            } else {
                // Was unbounded: a banner that never leaves (or a stuck banner flag) looped forever.
                if (++identityBannerWaits <= MAX_BANNER_WAITS)
                    return PlannedAction.waitFor(seen, "Верхний игровой баннер перекрыл имя героя; жду ухода баннера для надёжной верификации ("
                        + identityBannerWaits + "/" + MAX_BANNER_WAITS + ")", BANNER_WAIT_MS);
                return PlannedAction.stop(seen, "Баннер так и не открыл имя героя, портрет неуверен — стоп без записи");
            }
        } else if (pm.classIdx > 0 && nr.heroClassIdx > 0) {
            if (pm.classIdx != nr.heroClassIdx) {
                return PlannedAction.stop(seen,
                    "Конфликт идентификации героя: портрет=«" + pm.nameRu + "» (" + fmt2(pm.confidence)
                    + ") != OCR имени=«" + nr.matchedHeroRu + "» (" + fmt2(nr.confidence) + ") — запись запрещена");
            }
            resolvedIdx = pm.classIdx;
        } else if (pm.classIdx > 0 && pm.confidence >= 0.92f) {
            resolvedIdx = pm.classIdx;
        } else if (nr.heroClassIdx > 0 && nr.confidence >= 0.92f) {
            resolvedIdx = nr.heroClassIdx;
        } else {
            return PlannedAction.stop(seen, "Личность героя не подтверждена ни портретом, ни OCR имени — запись запрещена");
        }

        String code = HeroIdCnn.HERO_CODES[resolvedIdx];
        if (code.equals(lastFinishedHeroCode)) {
            return retryNextHeroTransition(bm,sr,seen,HeroIdCnn.HERO_NAMES_RU[resolvedIdx]);
        }
        if (visitedHeroCodes.contains(code)) {
            return PlannedAction.stop(seen, "Повтор уже осмотренного героя «" + HeroIdCnn.HERO_NAMES_RU[resolvedIdx] + "» — граница закрытых героев не подтверждена");
        }
        nextHeroRetries = 0;
        // Находка 41: новый (не повторный) герой подтверждён на своей карточке — переход от
        // предыдущего завершён; исполнитель может сразу очистить уже принятые снимки.
        heroIdentityConfirmations++;

        RuTextOcrCnn.CardStatsRead stats = ocrCnn.readCardStats(bm);
        RuTextOcrCnn.SquadRead squadRead = ocrCnn.observeCardSquad(bm);
        String observedSquad = squadRead.value;
        if (!stats.crossCheckedOk) {
            // Identity above is already resolved; numeric failure is not identity failure.
            curHeroCode=code;curHeroId=HeroIdCnn.HERO_IDS[resolvedIdx];
            curHeroNameRu=HeroIdCnn.HERO_NAMES_RU[resolvedIdx];
            curHeroObs=new JSONObject();
            try {
                JSONObject lines=new JSONObject();
                if(stats.lines!=null)for(Map.Entry<String,RuTextOcrCnn.OcrLine> entry:stats.lines.entrySet()) {
                    RuTextOcrCnn.OcrLine line=entry.getValue();
                    if(line!=null)lines.put(entry.getKey(),new JSONObject().put("raw",line.rawText)
                        .put("confidence",line.confidence).put("t_valid",line.tValid));
                }
                curHeroObs.put("card_stats_read",new JSONObject().put("bm",stats.bm).put("level",stats.level)
                    .put("attack",stats.attack).put("health",stats.health).put("defense",stats.defense)
                    .put("leadership",stats.leadership).put("cross_checked",false).put("ocr_lines",lines));
            }catch(JSONException e){throw new IllegalStateException("Не удалось зафиксировать чтение чисел",e);}
            return rejectStatRead(sr,seen,"Сводные численные параметры героя не прошли перекрёстную проверку OCR");
        }

        // Retry ONLY on an already identified card. Unknown never means "no squad".
        squadReadRetries++;
        if (observedSquad == null && "glyph_ambiguous".equals(squadRead.reason) && squadReadRetries <= 2) {
            return PlannedAction.waitSettle(seen, "Перечитываю значок отряда героя «"
                + HeroIdCnn.HERO_NAMES_RU[resolvedIdx] + "»: " + squadRead.reason);
        }
        // Уведомление игры сверху закрывает карточку на пару секунд (отчёт 16.12: Гриффит и Селия — «banner», отряд
        // остался неизвестным): ждём, пока оно уйдёт, — до 4 раз по 900 мс, та же карточка, без нажатий.
        if (observedSquad == null && "banner".equals(squadRead.reason) && squadReadRetries <= SQUAD_BANNER_RETRIES) {
            return PlannedAction.waitFor(seen, "Жду, пока уведомление сверху откроет значок отряда героя «"
                + HeroIdCnn.HERO_NAMES_RU[resolvedIdx] + "»", SQUAD_BANNER_WAIT_MS);
        }
        JSONObject squadObservation = squadRead.toJson();
        try { squadObservation.put("attempts", squadReadRetries); }
        catch (JSONException ignored) {}

        // Закрытый герой с шаблонными статами превью (15971 / 2236301 / 15971 / 350) -> Шаг 11
        if ("15971".equals(stats.attack) && "2236301".equals(stats.health)
                && "15971".equals(stats.defense) && "350".equals(stats.leadership)) {
            return PlannedAction.stop(seen, "Прочитаны статы превью, но модель не подтвердила закрытого героя — стоп без нажатия и без статуса успеха");
        }

        curHeroCode = code;
        curHeroId = HeroIdCnn.HERO_IDS[resolvedIdx];
        curHeroNameRu = HeroIdCnn.HERO_NAMES_RU[resolvedIdx];
        curHeroRarity = HeroIdCnn.HERO_RARITIES[resolvedIdx];
        curHeroBm = stats.bm;
        curHeroLevel = stats.level;
        curEquipSlotBoxes = resolveFourEquipSlots(bm, sr);
        curHeroSlotEquipped = new boolean[4];
        curHeroSlotSigs = new float[4][];
        curHeroSlotBadgeLevels = new String[4];
        boolean topBannerOccludedOnCard = sr.flag("overlay_top_banner") >= 0.45f;
        for (int i = 0; i < 4; i++) {
            float[] box = curEquipSlotBoxes[i];
            curHeroSlotSigs[i] = VerifiedEquipmentCache.computeSlotIconSignature(bm, box[0], box[1], box[2], box[3]);
            EquipmentTable.IconRead ir = EquipmentTable.analyzeSlotIcon(bm, i, box, topBannerOccludedOnCard);
            String badgeLv = (!ir.badgeLevel.isEmpty() && ir.levelReject <= 22.5f)
                ? VerifiedEquipmentCache.normalizeBadgeLevel(ir.badgeLevel)
                : readSlotBadgeLevel(bm, box);
            curHeroSlotBadgeLevels[i] = badgeLv;
            curHeroSlotEquipped[i] = ir.definitelyEmpty ? false : isSlotEquipped(bm, box, badgeLv);
        }
        int[][] cardTabs = HeroScreen.tabs(bm);
        curHeroTabCount = cardTabs != null && (cardTabs.length == 3 || cardTabs.length == 4) ? cardTabs.length : -1;
        // Надпись редкости — только для иконки (облик после возвышения). Редкость в игре только растёт:
        // надпись ниже табличной — ошибка чтения, отбрасывается.
        curHeroCardRarity = acceptCardRarity(HeroScreen.cardRarityBadge(bm), curHeroRarity);
        float[] exclBox = locateExclusiveWeaponSlot(bm);
        curHeroHasExclWeapon = (exclBox != null);
        curHeroExclWeaponSig = exclBox != null
            ? VerifiedEquipmentCache.computeSlotIconSignature(bm, exclBox[0], exclBox[1], exclBox[2], exclBox[3])
            : null;
        curHeroAllEquipSlotsVerified = false;

        // Новое условие: если герой ранее полностью осмотрен (включая полный набор >= 23 секций chart_sections),
        // и его БМ + все доспехи совпадают с локальной базой — сразу переходим к следующему герою по правой стрелке «>»
        // (а если в старом кэше ещё нет блока skills — пропускаем только статы/доспехи и быстро добираем нижние вкладки!).
        JSONObject cachedSnapCandidate = verifiedEquipCache != null
            ? verifiedEquipCache.getVerifiedHeroSnapshot(curHeroCode) : null;
        boolean hasCachedChartSections = cachedSnapCandidate != null
            && isCompleteCachedChartSections(cachedSnapCandidate.optJSONArray("chart_sections"))
            && hasVerifiedStatSums(cachedSnapCandidate);
        if (hasCachedChartSections && cardStatsMatchSnapshot(stats, cachedSnapCandidate) && verifiedEquipCache.maySkipHero(
                curHeroCode, stats.bm, curHeroSlotEquipped, curHeroSlotSigs,
                curHeroSlotBadgeLevels, curHeroHasExclWeapon, curHeroExclWeaponSig,
                curHeroTabCount, "UR".equals(curHeroRarity))) {
            JSONObject fastHero = cachedSnapCandidate;
            try {
                JSONObject cachedPopups = fastHero.optJSONObject("stat_popups");
                healCachedHealthPopupLabels(cachedPopups);
                fastHero.put("hero_code", curHeroCode);
                fastHero.put("hero_id", curHeroId);
                fastHero.put("name", curHeroNameRu);
                fastHero.put("rarity", curHeroRarity);
                if (curHeroCardRarity != null) fastHero.put("card_rarity", curHeroCardRarity);
                fastHero.put("bm", stats.bm);
                fastHero.put("level", stats.level);
                // Old snapshot is never evidence of a NEW assignment.
                fastHero.remove("squad");
                fastHero.remove("squad_observed");
                fastHero.remove("squad_source");
                fastHero.put("squad_observation", squadObservation);
                if (observedSquad != null) {
                    fastHero.put("squad", observedSquad);
                    fastHero.put("squad_observed", true);
                }
                fastHero.put("attack", popupTotalOrFallback(cachedPopups, "attack", stats.attack));
                fastHero.put("health", popupTotalOrFallback(cachedPopups, "health", stats.health));
                fastHero.put("defense", popupTotalOrFallback(cachedPopups, "defense", stats.defense));
                fastHero.put("leadership", popupTotalOrFallback(cachedPopups, "leadership", stats.leadership));
            } catch (JSONException ignored) {
            }
            if (!hasCompleteSkills(fastHero) || needsSkillRefresh(fastHero)) {
                curHeroObs = fastHero;
                try {
                    curHeroObs.put("inspection_complete", false);
                    curHeroObs.remove("skipped_unchanged_hero");
                    curHeroObs.remove("skills");
                    curHeroObs.remove("skill_tab_confirmation");
                    curHeroObs.remove("skill_read_audit");
                    curHeroObs.remove("skill_reader_revision");
                    curHeroObs.put("skill_revalidation_required",true);
                    curHeroObs.put("subtabs", new JSONObject());
                } catch (JSONException ignored) {
                }
                curHeroAllEquipSlotsVerified = true;
                subTabCursor = 1;
                subPhase = HeroSubPhase.HERO_SUBTABS;
                return handleHeroSubTabs(bm, sr, seen);
            }
            try {
                fastHero.put("inspection_complete", true);
                fastHero.put("skipped_unchanged_hero", true);
            } catch (JSONException ignored) {
            }
            String finishedName = curHeroNameRu;
            PlannedAction next = safeNextHeroTap(bm,sr,seen,
                "Шаг 4: у героя «" + finishedName + "» БМ (" + stats.bm + ") и доспехи совпадают с базой — перехожу к следующему герою по стрелке «>»");
            if (ACT_TAP.equals(next.kind)) {
                visitedHeroCodes.add(curHeroCode);
                lastFinishedHeroCode = curHeroCode;
                resetHeroState();
            }
            // The completed record predates the navigation and may be saved
            // even if a missing/unsafe arrow stops the route.
            return next.withCompletedHero(fastHero);
        }

        curHeroObs = new JSONObject();
        try {
            curHeroObs.put("hero_code", curHeroCode);
            curHeroObs.put("hero_id", curHeroId);
            curHeroObs.put("name", curHeroNameRu);
            curHeroObs.put("rarity", curHeroRarity);
            if (curHeroCardRarity != null) curHeroObs.put("card_rarity", curHeroCardRarity);
            curHeroObs.put("portrait_conf", Math.round(pm.confidence * 10000.0) / 10000.0);
            curHeroObs.put("name_ocr", nr.matchedHeroRu == null ? "" : nr.matchedHeroRu);
            curHeroObs.put("banner_occluded", nr.occludedByBanner);
            curHeroObs.put("bm", stats.bm);
            curHeroObs.put("level", stats.level);
            curHeroObs.put("squad_observation", squadObservation);
            if (observedSquad != null) {
                curHeroObs.put("squad", observedSquad);
                curHeroObs.put("squad_observed", true);
            }
            curHeroObs.put("attack", stats.attack);
            curHeroObs.put("health", stats.health);
            curHeroObs.put("defense", stats.defense);
            curHeroObs.put("leadership", stats.leadership);
            cardStatTotals[0] = parseCardStat(stats.attack);
            cardStatTotals[1] = parseCardStat(stats.health);
            cardStatTotals[2] = parseCardStat(stats.defense);
            cardStatTotals[3] = parseCardStat(stats.leadership);
            curHeroObs.put("inspection_complete", false);
            curHeroObs.put("stat_popups", new JSONObject());
            curHeroObs.put("equipment_slots", new JSONObject());
            curHeroObs.put("subtabs", new JSONObject());
        } catch (JSONException ignored) {
        }

        statPopupIndex = 0;
        java.util.Arrays.fill(statPopupDone, false);
        statPopupOpen = false;
        statPopupCloseRetries = 0;
        statPopupOpenWaitRetries = 0;
        statPopupOcclusionRetries = 0;
        // Сразу открываем полную диаграмму «Характеристики героя» (без предварительного прокликивания 4 плашек):
        // первые 4 секции диаграммы дают те же разбивки Атаки/Здоровья/Защиты/Лидерства, а STAT_POPUP
        // вызывается только точечно как резерв, если какая-то из 4 базовых секций не сошлась при прокрутке.
        subPhase = HeroSubPhase.STATS_CHART_OPEN;
        return stepHeroInspection(bm, sr, seen, "");
    }

    private PlannedAction handleStatPopups(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        if (statPopupOpen) {
            // Если кадр захвачен во время анимации открытия/закрытия предыдущей подсказки — ждём до 2 раз и при необходимости повторяем тап 1 раз
            if ("HERO_CARD_STATS".equals(sr.scene) && statPopupOpenWaitRetries < 4) {
                statPopupOpenWaitRetries++;
                if (statPopupOpenWaitRetries <= 2) {
                    return PlannedAction.waitSettle(seen,
                        "Шаг 5: жду появления всплывающего окна «" + STAT_NAMES_RU[statPopupIndex] + "» (" + statPopupOpenWaitRetries + "/2)");
                }
                if (statPopupOpenWaitRetries == 4) {
                    // Находка 39 («Гренвальд» 878127de, шаг 36): ответ на повторный тап проверялся на первом же
                    // кадре. Ещё один устоявшийся кадр; третьего нажатия нет (повторное закрыло бы окно).
                    return PlannedAction.waitSettle(seen,
                        "Шаг 5: жду окно «" + STAT_NAMES_RU[statPopupIndex] + "» после повторного нажатия");
                }
                if (lastStatTapX > 0f && lastStatTapY > 0f && verifySameHeroOnCard(bm)) {
                    return safeTap(sr, lastStatTapX, lastStatTapY, seen,
                        "Шаг 5: всплывающее окно «" + STAT_NAMES_RU[statPopupIndex] + "» ещё не открылось — повторяю нажатие (1/1)",
                        "Параметр «" + STAT_NAMES_RU[statPopupIndex] + "» (" + STAT_KEYS[statPopupIndex] + ")");
                }
            }
            if (!"STAT_POPUP".equals(sr.scene)) {
                return rejectStatRead(sr, seen,
                    "Ожидалось всплывающее окно показателя «" + STAT_NAMES_RU[statPopupIndex] + "» (STAT_POPUP), получено " + sr.scene + " — стоп без записи");
            }
            statPopupOpenWaitRetries = 0;

            SceneUiCnn.UiBox pbox = sr.box("stat_popup_box", 0.25f);
            if (pbox == null) {
                if (++statPopupOcclusionRetries <= MAX_POPUP_OCCLUSION_RETRIES) {
                    return PlannedAction.waitSettle(seen,
                        "Шаг 5: границы всплывающего окна «" + STAT_NAMES_RU[statPopupIndex] + "» ещё не стабилизировались — жду (" + statPopupOcclusionRetries + "/" + MAX_POPUP_OCCLUSION_RETRIES + ")");
                }
                return rejectStatRead(sr, seen,
                    "Границы всплывающего окна «" + STAT_NAMES_RU[statPopupIndex] + "» не подтверждены — стоп без недостоверных данных");
            }

            if (isStatPopupOccluded(bm, pbox)) {
                if (++statPopupOcclusionRetries <= MAX_POPUP_OCCLUSION_RETRIES) {
                    return PlannedAction.waitSettle(seen,
                        "Шаг 5: системное перекрытие (громкость/уведомление) закрывает окно «" + STAT_NAMES_RU[statPopupIndex]
                        + "» — жду исчезновения (" + statPopupOcclusionRetries + "/" + MAX_POPUP_OCCLUSION_RETRIES + ")");
                }
                return rejectStatRead(sr, seen,
                    "Окно показателя «" + STAT_NAMES_RU[statPopupIndex] + "» остаётся перекрытым системной панелью — стоп без принятия неполных данных");
            }

            JSONObject beforeSumCheck = currentStatSumCheck(STAT_KEYS[statPopupIndex]);
            JSONObject popupData = readVerifiedStatPopup(bm, pbox, STAT_KEYS[statPopupIndex]);
            if (popupData == null) {
                if (++statPopupOcclusionRetries <= MAX_POPUP_OCCLUSION_RETRIES) {
                    return PlannedAction.waitSettle(seen,
                        "Шаг 5: числа в окне «" + STAT_NAMES_RU[statPopupIndex] + "» не прошли полную сверку суммы — повторная съёмка ("
                        + statPopupOcclusionRetries + "/" + MAX_POPUP_OCCLUSION_RETRIES + ")");
                }
                JSONObject afterSumCheck = currentStatSumCheck(STAT_KEYS[statPopupIndex]);
                String sumFailure = afterSumCheck != beforeSumCheck
                    ? describeStatSumFailure(afterSumCheck, STAT_NAMES_RU[statPopupIndex]) : null;
                return rejectStatRead(sr, seen, sumFailure != null ? sumFailure
                    : "Не удалось полностью прочитать и сверить числа в окне «"
                        + STAT_NAMES_RU[statPopupIndex] + "» — стоп без записи");
            }

            long popupTotal = popupData.optLong("total", -1L);
            if (!statTotalMatchesCard(cardStatTotals[statPopupIndex], popupTotal)) {
                if (++statPopupOcclusionRetries <= MAX_POPUP_OCCLUSION_RETRIES) {
                    return PlannedAction.waitSettle(seen,
                        "Шаг 5: итог окна «" + STAT_NAMES_RU[statPopupIndex] + "» (" + popupTotal
                        + ") не совпал с карточкой (" + cardStatTotals[statPopupIndex] + ") — повторная съёмка ("
                        + statPopupOcclusionRetries + "/" + MAX_POPUP_OCCLUSION_RETRIES + ")");
                }
                return rejectStatRead(sr, seen, describeCardMismatch(STAT_NAMES_RU[statPopupIndex],
                    "окна", popupTotal, cardStatTotals[statPopupIndex]));
            }

            if (isClientGlobalBonusDesynced(popupData, STAT_KEYS[statPopupIndex], curHeroBm)) {
                curHeroObs = null;
                return PlannedAction.stop(seen,
                    "Сбой клиента игры после обрыва сети: глобальные бонусы аккаунта (Здания/Ворон) = 0 при БМ "
                    + (curHeroBm == null ? "?" : curHeroBm) + " — перезапустите игру перед обходом, стоп без записи");
            }

            try {
                curHeroObs.getJSONObject("stat_popups").put(STAT_KEYS[statPopupIndex], popupData);
                long verifiedTotal = popupData.optLong("total", -1L);
                if (verifiedTotal > 0L) {
                    curHeroObs.put(STAT_KEYS[statPopupIndex], Long.toString(verifiedTotal));
                }
            } catch (JSONException ignored) {
            }
            int closedIdx = statPopupIndex;
            String closedStatRu = STAT_NAMES_RU[closedIdx];
            statPopupDone[closedIdx] = true;
            statPopupOpen = false;
            statPopupCloseRetries = 0;
            statPopupOcclusionRetries = 0;
            statPopupIndex++;

            // Повторное нажатие на тот же самый показатель («Атака» / «Здоровье» / «Защита» / «Лидерство»)
            // штатно сворачивает его всплывающее окно; сама полоса показателей всегда ниже pbox (y≈0.725 на 16:9, y≈0.775 на 20:9).
            boolean is169 = (bm.getWidth() / (float) bm.getHeight()) > 0.51f;
            float[] defXs = {0.155f, 0.385f, 0.615f, 0.840f};
            float closeTx = (lastStatTapY >= 0.65f && lastStatTapY <= 0.81f) ? lastStatTapX : defXs[closedIdx];
            float closeTy = (lastStatTapY >= 0.65f && lastStatTapY <= 0.81f) ? lastStatTapY : (is169 ? 0.725f : 0.775f);
            if (sr.isTapInsideDangerZone(closeTx, closeTy)) {
                closeTx = 0.27f;
                closeTy = 0.17f;
            }
            return safeTap(sr, closeTx, closeTy, seen,
                "Шаг 5: окно «" + closedStatRu + "» прочитано и сверено; закрываю повторным нажатием на «" + closedStatRu + "»",
                "Повторное нажатие «" + closedStatRu + "» (закрытие окна)");
        }

        if ("STAT_POPUP".equals(sr.scene) && statPopupCloseRetries < 3) {
            statPopupCloseRetries++;
            float retryX, retryY;
            if (statPopupCloseRetries == 1) {
                retryX = 0.27f;
                retryY = 0.17f;
            } else if (statPopupCloseRetries == 2 && lastStatTapY >= 0.65f && lastStatTapY <= 0.81f
                    && !sr.isTapInsideDangerZone(lastStatTapX, lastStatTapY)) {
                retryX = lastStatTapX;
                retryY = lastStatTapY;
            } else {
                retryX = 0.50f;
                retryY = 0.23f;
            }
            return safeTap(sr, retryX, retryY, seen,
                "Шаг 5: всплывающее окно показателя ещё на экране — повторяю закрытие (" + statPopupCloseRetries + "/3)",
                "Повторное закрытие окна показателя");
        }

        if ("HERO_STATS_DIALOG".equals(sr.scene) && chartCloseRetries < 2) {
            chartCloseRetries++;
            if (chartCloseRetries == 1) {
                return PlannedAction.waitSettle(seen,
                    "Шаг 5: жду закрытия окна диаграммы характеристик перед точечной проверкой показателя (1/2)");
            }
            SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
            if (closeX != null) {
                return safeTap(sr, closeX.cx, closeX.cy, seen,
                    "Шаг 5: диаграмма характеристик ещё открыта — повторяю нажатие «✕» (2/2)",
                    "Повтор «✕» таблицы параметров");
            }
            return PlannedAction.back(seen,
                "Шаг 5: закрываю окно диаграммы характеристик системным «Назад» (2/2)",
                "Системное «Назад» (таблица параметров)");
        }

        if (!"HERO_CARD_STATS".equals(sr.scene)) {
            return PlannedAction.stop(seen, "Ожидался возврат на карточку героя HERO_CARD_STATS после закрытия окна показателя, получено " + sr.scene + " — стоп");
        }
        chartCloseRetries = 0;
        statPopupCloseRetries = 0;

        // После закрытия каждого окна подтверждаем, что окно исчезло и перед нами та же карточка нужного героя
        if (statPopupIndex > 0 && !verifySameHeroOnCard(bm)) {
            return PlannedAction.stop(seen, "После закрытия окна показателя не подтверждена карточка героя «" + curHeroNameRu + "» — стоп");
        }

        while (statPopupIndex < 4 && statPopupDone[statPopupIndex]) {
            statPopupIndex++;
        }

        if (statPopupIndex >= 4) {
            subPhase = HeroSubPhase.EXCL_WEAPON_OPEN;
            return stepHeroInspection(bm, sr, seen, "");
        }

        Map<String, float[]> statBoxes = RuTextOcrCnn.locateCardStatBoxes(bm);
        String key = STAT_KEYS[statPopupIndex];
        String nameRu = STAT_NAMES_RU[statPopupIndex];
        float[] sb = statBoxes.get(key);
        float tx, ty;
        if (sb != null) {
            tx = 0.5f * (sb[0] + sb[2]);
            ty = Math.max(0.68f, 0.5f * (sb[1] + sb[3]) - 0.015f);
        } else {
            boolean is169 = (bm.getWidth() / (float) bm.getHeight()) > 0.51f;
            float[] defXs = {0.155f, 0.385f, 0.615f, 0.840f};
            tx = defXs[statPopupIndex];
            ty = is169 ? 0.725f : 0.778f;
        }
        lastStatTapX = tx;
        lastStatTapY = ty;
        statPopupOpen = true;
        statPopupOpenWaitRetries = 0;
        statPopupOcclusionRetries = 0;
        return safeTap(sr, tx, ty, seen,
            "Шаг 5: открываю окно показателя «" + nameRu + "» (" + (statPopupIndex + 1) + "/4) для героя «" + curHeroNameRu + "»",
            "Параметр «" + nameRu + "» (" + key + ")");
    }

    private PlannedAction handleEquipmentSlots(Bitmap bm, SceneUiCnn.SceneResult sr, String seen, String sourceRef) {
        if ("STAT_POPUP".equals(sr.scene) && unexpectedPopupDismissRetries < 2) {
            unexpectedPopupDismissRetries++;
            return dismissUnexpectedStatPopup(sr, seen, "Шаг 8: закрываю всплывающую подсказку перед проверкой доспехов");
        }
        if (!"HERO_CARD_STATS".equals(sr.scene)) {
            return PlannedAction.stop(seen, "Перед проверкой слотов снаряжения экран не является HERO_CARD_STATS (" + sr.scene + ") — стоп");
        }
        unexpectedPopupDismissRetries = 0;
        if (curEquipSlotBoxes == null) {
            curEquipSlotBoxes = resolveFourEquipSlots(bm, sr);
        }
        if (curHeroSlotEquipped == null || curHeroSlotSigs == null || curHeroSlotBadgeLevels == null) {
            curHeroSlotEquipped = new boolean[4];
            curHeroSlotSigs = new float[4][];
            curHeroSlotBadgeLevels = new String[4];
        }
        if (curHeroSlotDone == null || curHeroIconReads == null || curHeroDialogResolved == null
                || curHeroSlotFromCache == null) {
            curHeroSlotDone = new boolean[4];
            curHeroIconReads = new EquipmentTable.IconRead[4];
            curHeroDialogResolved = new EquipmentTable.EquipEntry[4];
            curHeroSlotFromCache = new boolean[4];
        }

        boolean topBannerOccluded = sr.flag("overlay_top_banner") >= 0.45f;

        // 1) Считываем сигнатуры, уровни и иконки для всех ещё не закрытых слотов (0..3)
        for (int i = 0; i < 4; i++) {
            if (curHeroSlotDone[i]) continue;
            String slotKey = SLOT_KEYS[i];
            float[] box = curEquipSlotBoxes[i];
            float[] sig = VerifiedEquipmentCache.computeSlotIconSignature(bm, box[0], box[1], box[2], box[3]);
            EquipmentTable.IconRead ir = EquipmentTable.analyzeSlotIcon(bm, i, box, topBannerOccluded);
            String badgeLv = (!ir.badgeLevel.isEmpty() && ir.levelReject <= 22.5f)
                ? VerifiedEquipmentCache.normalizeBadgeLevel(ir.badgeLevel)
                : readSlotBadgeLevel(bm, box);
            boolean equipped = ir.definitelyEmpty ? false : isSlotEquipped(bm, box, badgeLv);

            curHeroSlotSigs[i] = sig;
            curHeroSlotBadgeLevels[i] = badgeLv;
            curHeroSlotEquipped[i] = equipped;
            curHeroIconReads[i] = ir;

            if (!equipped) {
                curHeroDialogResolved[i] = EquipmentTable.EquipEntry.empty(i);
                try {
                    curHeroObs.getJSONObject("equipment_slots").put(slotKey,
                        curHeroDialogResolved[i].toSlotJson("", "icon_table_verified"));
                } catch (JSONException ignored) {
                }
                curHeroSlotDone[i] = true;
                continue;
            }

            if (verifiedEquipCache != null && !curHeroEquipCacheRejected
                    && verifiedEquipCache.maySkipSlot(curHeroCode, slotKey, sig, badgeLv)) {
                JSONObject cachedDetails = verifiedEquipCache.getVerifiedSlotDetails(curHeroCode, slotKey, sig, badgeLv);
                EquipmentTable.EquipEntry cachedEntry = reconstructEntryFromSlotJson(slotKey, cachedDetails);
                // Cache validation and retrieval are separate calls. Never finish a slot
                // if details disappeared or could not be reconstructed in between.
                if (cachedEntry != null && cachedDetails != null) {
                    try {
                        cachedDetails.put("skipped_from_verified_cache", true);
                        cachedDetails.put("badge_level", badgeLv);
                        curHeroObs.getJSONObject("equipment_slots").put(slotKey, cachedDetails);
                        curHeroDialogResolved[i] = cachedEntry;
                        curHeroSlotDone[i] = true;
                        curHeroSlotFromCache[i] = true;
                    } catch (JSONException ignored) {
                    }
                }
            }
        }

        // 2) Перекрёстная проверка всех 4 иконок (и уже открытых/кэшированных слотов) по «Бонусу снаряжения»:
        // если по иконкам и таблице доспех понятен однозначно — в окно предмета НЕ заходим!
        long[] popupEquipBonus = EquipmentTable.extractPopupEquipmentBonus(curHeroObs);
        // A star-stage upgrade keeps the badge level and the icon signature, so a stale cache
        // entry passes maySkipSlot. Cached slots that cannot add up to «Бонус снаряжения» are
        // dropped and re-read from the icons (or the item window) like on the first visit.
        if (!curHeroEquipCacheRejected && anyCachedSlot()
                && EquipmentTable.fixedSlotsContradictPopupBonus(curHeroIconReads, curHeroDialogResolved, popupEquipBonus)) {
            rejectCachedSlots(popupEquipBonus);
        }
        EquipmentTable.EquipEntry[] solved = EquipmentTable.resolveFourSlotsWithPopupBonus(
            curHeroIconReads, curHeroDialogResolved, popupEquipBonus);
        if (solved != null) {
            for (int i = 0; i < 4; i++) {
                if (curHeroSlotDone[i]) continue;
                EquipmentTable.EquipEntry entry = solved[i];
                String slotKey = SLOT_KEYS[i];
                String normLv = Integer.toString(entry.level);
                curHeroSlotBadgeLevels[i] = normLv;
                JSONObject slotJson = entry.toSlotJson(normLv, "icon_table_verified");
                try {
                    slotJson.put("hero_code", curHeroCode);
                    slotJson.put("hero_name", curHeroNameRu);
                    curHeroObs.getJSONObject("equipment_slots").put(slotKey, slotJson);
                    if (entry.equipped && verifiedEquipCache != null && curHeroSlotSigs[i] != null) {
                        verifiedEquipCache.putVerifiedSlot(
                            curHeroCode, slotKey, curHeroSlotSigs[i], normLv,
                            "icon_table:" + curHeroCode + ":" + slotKey, slotJson,
                            true, true, true
                        );
                    }
                } catch (Exception ignored) {
                }
                curHeroSlotDone[i] = true;
            }
            return finishAllEquipmentSlots(bm, sr, seen);
        }

        // 3) Если хотя бы один слот не понят однозначно — выбираем его, заходим в EQUIPMENT_DIALOG, убеждаемся и выходим!
        int nextIdx = -1;
        if (popupEquipBonus != null) {
            for (int i = 0; i < 4; i++) {
                if (curHeroSlotDone[i]) continue;
                EquipmentTable.IconRead ir = curHeroIconReads[i];
                if (ir == null || !ir.confident || !ir.starsClean) {
                    nextIdx = i;
                    break;
                }
            }
        }
        if (nextIdx < 0) {
            for (int i = 0; i < 4; i++) {
                if (!curHeroSlotDone[i]) {
                    nextIdx = i;
                    break;
                }
            }
        }

        if (nextIdx >= 0) {
            equipSlotIndex = nextIdx;
            curHeroDialogsOpenedCount++;
            String slotKey = SLOT_KEYS[equipSlotIndex];
            float[] box = curEquipSlotBoxes[equipSlotIndex];
            curSlotSig = curHeroSlotSigs[equipSlotIndex];
            curSlotBadgeLevel = curHeroSlotBadgeLevels[equipSlotIndex] != null
                ? curHeroSlotBadgeLevels[equipSlotIndex] : "";
            curSlotIconPng = encodeSubBitmapPng(bm, box[0], box[1], box[2], box[3]);
            curSlotDetails = new JSONObject();
            curSlotObservationId = null;
            curSlotUpgradeOk = false;
            curSlotBaseStatsOk = false;
            curSlotPromoteOk = false;
            try {
                curSlotDetails.put("hero_code", curHeroCode);
                curSlotDetails.put("hero_name", curHeroNameRu);
                curSlotDetails.put("slot_key", slotKey);
                curSlotDetails.put("card_badge_level", curSlotBadgeLevel);
            } catch (JSONException ignored) {
            }

            equipDialogOpenWaitRetries = 0;
            subPhase = HeroSubPhase.EQUIP_DIALOG_UPGRADE_READ;
            float tx = 0.5f * (box[0] + box[2]);
            float ty = 0.5f * (box[1] + box[3]);
            return safeTap(sr, tx, ty, seen,
                "Шаг 8: слот «" + slotKey + "» (Lv." + (curSlotBadgeLevel.isEmpty() ? "?" : curSlotBadgeLevel)
                    + ") требует уточнения — захожу в окно предмета для проверки",
                "Слот снаряжения «" + slotKey + "»");
        }

        return finishAllEquipmentSlots(bm, sr, seen);
    }

    /**
     * The card number (CNN and template agree) and the window/chart total are two reads of the
     * same number on the same screen. The sum check only bounds the total to ±ABS_STAT_TOLERANCE
     * (rows are rounded), so a last-digit misread of the total by 1–4 (5↔6, 6↔8) passes it; and
     * alternative row crops are searched until the sum fits. The card is the exact anchor: a
     * total is written only if it equals the card. No card value (-1) is never a match.
     */
    static boolean statTotalMatchesCard(long cardTotal, long windowTotal) {
        return cardTotal > 0L && windowTotal == cardTotal;
    }

    static String describeCardMismatch(String label, String where, long windowTotal, long cardTotal) {
        return "Итог " + where + " «" + label + "» " + windowTotal + " не совпал с числом на карточке "
            + (cardTotal > 0L ? Long.toString(cardTotal) : "(нет)") + " — герой без записи";
    }

    static long parseCardStat(String s) {
        if (s == null || !s.trim().matches("[0-9]{1,12}")) return -1L;
        return Long.parseLong(s.trim());
    }

    /**
     * The skip path keeps the cached popups/chart and writes their totals as the hero's current
     * attack/health/defense/leadership. BM alone was the only "unchanged" evidence for them, and
     * BM is not a function of the four stats (idx92/idx95: same stats, different BM). The freshly
     * cross-checked card numbers must equal the snapshot, otherwise the hero is re-read. In a real
     * pass card and chart are read at the same moment, so a mismatch costs only a full re-read.
     */
    static boolean cardStatsMatchSnapshot(RuTextOcrCnn.CardStatsRead stats, JSONObject snap) {
        if (stats == null || snap == null) return false;
        JSONObject popups = snap.optJSONObject("stat_popups");
        String[][] pairs = {{"attack", stats.attack}, {"health", stats.health}, {"defense", stats.defense}, {"leadership", stats.leadership}};
        for (String[] p : pairs) {
            String cached = popupTotalOrFallback(popups, p[0], snap.optString(p[0], "")).trim();
            String card = p[1] == null ? "" : p[1].trim();
            if (card.isEmpty() || !card.equals(cached)) return false;
        }
        return true;
    }

    private static String popupTotalOrFallback(JSONObject popups, String statKey, String fallback) {
        if (popups != null) {
            JSONObject p = popups.optJSONObject(statKey);
            if (p != null) {
                long t = p.optLong("total", -1L);
                if (t > 0L) return Long.toString(t);
            }
        }
        return fallback == null ? "" : fallback;
    }

    private boolean anyCachedSlot() {
        if (curHeroSlotFromCache == null) return false;
        for (boolean b : curHeroSlotFromCache) if (b) return true;
        return false;
    }

    private void rejectCachedSlots(long[] popupEquipBonus) {
        curHeroEquipCacheRejected = true;
        org.json.JSONArray dropped = new org.json.JSONArray();
        for (int i = 0; i < 4; i++) {
            if (!curHeroSlotFromCache[i]) continue;
            String slotKey = SLOT_KEYS[i];
            EquipmentTable.EquipEntry stale = curHeroDialogResolved[i];
            dropped.put(slotKey + " " + (stale == null ? "?" : stale.starLabel()));
            curHeroSlotFromCache[i] = false;
            curHeroSlotDone[i] = false;
            curHeroDialogResolved[i] = null;
            try {
                curHeroObs.getJSONObject("equipment_slots").remove(slotKey);
            } catch (JSONException ignored) {
            }
            if (verifiedEquipCache != null) {
                try {
                    verifiedEquipCache.dropSlot(curHeroCode, slotKey);
                } catch (IOException ignored) {
                }
            }
        }
        try {
            JSONObject info = new JSONObject();
            info.put("dropped_slots", dropped);
            info.put("popup_bonus", new org.json.JSONArray()
                .put(popupEquipBonus[0]).put(popupEquipBonus[1]).put(popupEquipBonus[2]));
            curHeroObs.put("equipment_cache_rejected", info);
        } catch (JSONException ignored) {
        }
    }

    private PlannedAction finishAllEquipmentSlots(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        JSONObject slots = curHeroObs == null ? null : curHeroObs.optJSONObject("equipment_slots");
        for (int i = 0; i < 4; i++) {
            JSONObject slot = slots == null ? null : slots.optJSONObject(SLOT_KEYS[i]);
            if (curHeroSlotDone == null || curHeroSlotDone.length <= i || !curHeroSlotDone[i]
                    || curHeroSlotEquipped == null || curHeroSlotEquipped.length <= i || slot == null
                    || !slot.has("equipped") || slot.optBoolean("equipped", !curHeroSlotEquipped[i]) != curHeroSlotEquipped[i]
                    || (curHeroSlotEquipped[i] && (curHeroSlotBadgeLevels == null || curHeroSlotBadgeLevels.length <= i
                        || !VerifiedEquipmentCache.validSlotDetails(SLOT_KEYS[i],
                            VerifiedEquipmentCache.normalizeBadgeLevel(curHeroSlotBadgeLevels[i]), slot)))) {
                curHeroAllEquipSlotsVerified = false;
                return PlannedAction.stop(seen, "Шаг 8: слот «" + SLOT_KEYS[i]
                    + "» не подтверждён таблицей или противоречит бейджу — стоп без отметки полного осмотра");
            }
        }
        if (curHeroObs != null) {
            try {
                curHeroObs.put("equipment_resolved_from_icons", curHeroDialogsOpenedCount == 0);
                long[] popupBonus = EquipmentTable.extractPopupEquipmentBonus(curHeroObs);
                long[] slotsBonus = EquipmentTable.slotsBonus(curHeroDialogResolved);
                curHeroObs.put("equipment_bonus_check", popupBonus == null || slotsBonus == null ? "unknown"
                    : java.util.Arrays.equals(popupBonus, slotsBonus) ? "match" : "mismatch");
                curHeroObs.put("equipment_dialogs_opened", curHeroDialogsOpenedCount);
            } catch (JSONException ignored) {
            }
        }
        equipSlotIndex = 4;
        curHeroAllEquipSlotsVerified = true;
        subPhase = HeroSubPhase.HERO_SUBTABS;
        subTabCursor = 1;
        return handleHeroSubTabs(bm, sr, seen);
    }

    private static EquipmentTable.EquipEntry reconstructEntryFromSlotJson(String slotKey, JSONObject det) {
        if (det == null) return null;
        String rarity = det.optString("rarity", "");
        if (rarity.isEmpty() || !det.has("level")) return null;
        int lv = det.optInt("level", -1);
        int st = det.optInt("stars", 0);
        int sg = det.optInt("star_stage", 0);
        return EquipmentTable.lookup(slotKey, rarity, lv, st, sg);
    }

    private PlannedAction handleEquipUpgradeRead(Bitmap bm, SceneUiCnn.SceneResult sr, String seen, String sourceRef) {
        if (!"EQUIPMENT_DIALOG".equals(sr.scene)) {
            if ("HERO_CARD_STATS".equals(sr.scene) && equipDialogOpenWaitRetries < 2) {
                equipDialogOpenWaitRetries++;
                return PlannedAction.waitSettle(seen,
                    "Шаг 8: жду появления окна предмета (" + equipDialogOpenWaitRetries + "/2)");
            }
            return PlannedAction.stop(seen, "Ожидалось окно снаряжения EQUIPMENT_DIALOG, получено " + sr.scene + " — стоп");
        }
        equipDialogOpenWaitRetries = 0;
        JSONArray upgLines = readLinesInRegion(bm, 0.08f, 0.36f, 0.92f, 0.72f, 6);
        try {
            curSlotDetails.put("upgrade_tab_lines", upgLines);
        } catch (JSONException ignored) {
        }
        curSlotUpgradeOk = true;

        // Быстрая верификация на первом же экране («зашёл, убедился, вышел»):
        // если крупная иконка и оранжевый БМ однозначно совпали с эталонной таблицей — сразу жмём «✕»!
        EquipmentTable.EquipEntry verified = EquipmentTable.verifyOpenDialog(bm, SLOT_KEYS[equipSlotIndex]);
        if (verified != null) {
            if (curHeroDialogResolved != null && equipSlotIndex >= 0 && equipSlotIndex < 4) {
                curHeroDialogResolved[equipSlotIndex] = verified;
            }
            String exactLv = Integer.toString(verified.level);
            if (curSlotBadgeLevel == null || curSlotBadgeLevel.isEmpty()) {
                curSlotBadgeLevel = exactLv;
            }
            JSONObject tableJson = verified.toSlotJson(exactLv, "dialog_table_verified");
            java.util.Iterator<String> keys = tableJson.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                try {
                    curSlotDetails.put(k, tableJson.get(k));
                } catch (JSONException ignored) {
                }
            }
        }

        if (rawEquipStore != null && curSlotIconPng != null) {
            try {
                String ref = (sourceRef == null || sourceRef.trim().isEmpty())
                    ? ("cnn_route:" + curHeroCode + ":" + SLOT_KEYS[equipSlotIndex]) : sourceRef;
                curSlotObservationId = rawEquipStore.append(curSlotIconPng, ref, curSlotDetails);
            } catch (IOException ignored) {
            }
        }

        if (verified != null) {
            SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
            if (closeX != null) {
                curSlotBaseStatsOk = true;
                curSlotPromoteOk = true;
                equipDialogCloseRetries = 0;
                subPhase = HeroSubPhase.EQUIP_DIALOG_CLOSE;
                return safeTap(sr, closeX.cx, closeX.cy, seen,
                    "Шаг 8: в окне подтверждён предмет «" + verified.itemNameRu + "» Ур." + verified.level
                        + " (" + verified.starLabel() + ", БМ " + verified.bm + ") — сразу выхожу «✕»",
                    "Кнопка «✕» окна снаряжения");
            }
        }

        SceneUiCnn.UiBox bang = sr.box("equip_base_info_btn", 0.25f);
        if (bang != null) {
            subPhase = HeroSubPhase.EQUIP_DIALOG_BASE_INFO_OPEN;
            return safeTap(sr, bang.cx, bang.cy, seen,
                "Шаг 8: вкладка «Улучшить» прочитана; нажимаю «!» для чтения базовых характеристик предмета",
                "Кнопка «!» базовых характеристик");
        }

        // Если на предмете нет кнопки «!», переходим к проверке верхней вкладки «Повысить»
        curSlotBaseStatsOk = true;
        return transitionToPromoteOrCloseEquip(bm, sr, seen);
    }

    private PlannedAction handleEquipBaseInfoReadAndClose(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        if (!"EQUIPMENT_DIALOG".equals(sr.scene)) {
            return PlannedAction.stop(seen, "Потеряно окно EQUIPMENT_DIALOG при чтении базовых характеристик «!» — стоп");
        }
        JSONArray innerLines = readLinesInRegion(bm, 0.10f, 0.30f, 0.90f, 0.68f, 5);
        try {
            curSlotDetails.put("base_info_lines", innerLines);
        } catch (JSONException ignored) {
        }
        curSlotBaseStatsOk = true;

        SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
        if (closeX == null) {
            return PlannedAction.stop(seen, "Не найдена кнопка «✕» внутреннего окна базовых характеристик — стоп");
        }
        subPhase = HeroSubPhase.EQUIP_DIALOG_BASE_INFO_CLOSE;
        return safeTap(sr, closeX.cx, closeX.cy, seen,
            "Шаг 8: базовые характеристики («!») прочитаны; закрываю вложенное окно кнопкой «✕»",
            "Кнопка «✕» окна базовых характеристик");
    }

    private PlannedAction handleEquipAfterBaseInfoClosed(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        if (!"EQUIPMENT_DIALOG".equals(sr.scene)) {
            return PlannedAction.stop(seen, "После закрытия вложенного окна «!» не остались в EQUIPMENT_DIALOG (" + sr.scene + ") — стоп");
        }
        return transitionToPromoteOrCloseEquip(bm, sr, seen);
    }

    private PlannedAction transitionToPromoteOrCloseEquip(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        float[] promTap = locateEquipUpperPromoteTab(bm);
        if (promTap != null) {
            if (promTap[2] < 0.5f) {
                // Вкладка «Улучшить» активна -> нажимаем верхнюю вкладку «Повысить»
                subPhase = HeroSubPhase.EQUIP_DIALOG_PROMOTE_TAB;
                return safeTap(sr, promTap[0], promTap[1], seen,
                    "Шаг 8: переключаюсь на верхнюю вкладку «Повысить» окна снаряжения (не трогая нижнюю кнопку прокачки!)",
                    "Верхняя вкладка «Повысить»");
            }
            // Уже активна верхняя вкладка «Повысить» -> читаем и закрываем
            return handleEquipPromoteReadAndClose(bm, sr, seen);
        }
        // Для SSR/SR-предметов без верхних вкладок «Улучшить/Повысить» чтение завершено без слепых нажатий!
        curSlotPromoteOk = true;
        SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
        if (closeX == null) {
            return PlannedAction.stop(seen, "Не найдена кнопка «✕» закрытия окна снаряжения — стоп");
        }
        equipDialogCloseRetries = 0;
        subPhase = HeroSubPhase.EQUIP_DIALOG_CLOSE;
        return safeTap(sr, closeX.cx, closeX.cy, seen,
            "Шаг 8: предмет (без верхней вкладки «Повысить») полностью осмотрен; закрываю окно «✕»",
            "Кнопка «✕» окна снаряжения");
    }

    private PlannedAction handleEquipPromoteReadAndClose(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        if (!"EQUIPMENT_DIALOG".equals(sr.scene)) {
            return PlannedAction.stop(seen, "Ожидалась вкладка «Повысить» окна EQUIPMENT_DIALOG, получено " + sr.scene + " — стоп");
        }
        JSONArray promLines = readLinesInRegion(bm, 0.08f, 0.38f, 0.92f, 0.72f, 6);
        try {
            curSlotDetails.put("promote_tab_lines", promLines);
        } catch (JSONException ignored) {
        }
        curSlotPromoteOk = true;

        SceneUiCnn.UiBox closeX = sr.box("dialog_close_x", 0.25f);
        if (closeX == null) {
            return PlannedAction.stop(seen, "Не найдена кнопка «✕» на вкладке «Повысить» окна снаряжения — стоп");
        }
        equipDialogCloseRetries = 0;
        subPhase = HeroSubPhase.EQUIP_DIALOG_CLOSE;
        return safeTap(sr, closeX.cx, closeX.cy, seen,
            "Шаг 8: вкладка «Повысить» прочитана; закрываю окно снаряжения кнопкой «✕»",
            "Кнопка «✕» окна снаряжения");
    }

    private static String heroTabScene(int index) {
        return new String[]{"HERO_CARD_STATS", "HERO_CARD_STARS", "HERO_CARD_SKILL", "HERO_CARD_AWAKEN"}[index];
    }

    private static String heroTabLabel(int index) {
        return new String[]{"Характеристики", "Звёзды", "Навык", "Пробуждение"}[index];
    }

    // 6: levels come only from each skill's own description after selecting its icon.
    static final int SKILL_READER_REVISION=6;

    static boolean needsSkillRefresh(JSONObject hero) {
        return hero!=null && (hero.has("skills") || hero.has("skill_tab_confirmation"))
            && hero.optInt("skill_reader_revision",0)<SKILL_READER_REVISION;
    }

    static boolean hasCompleteSkills(JSONObject hero) { return ProfileDb.hasCompleteSkills(hero); }

    static boolean hasVerifiedStatSums(JSONObject hero) { return ProfileDb.hasVerifiedStatSums(hero); }

    private JSONObject skillDiagnostic;
    private String skillFrameSource;
    private static final int MAX_SKILL_WALK_FRAMES=8;
    private int skillWalkNameBannerWaits=0;

    private PlannedAction startSkillWalk(Bitmap bm,SceneUiCnn.SceneResult sr,String seen,String source) {
        if(curHeroObs==null || curHeroNameRu==null || curHeroNameRu.isEmpty())
            return PlannedAction.stop(seen,"Шаг 9: нет текущего героя для чтения навыков — стоп");
        curHeroObs.remove("skills");curHeroObs.remove("skill_reader_revision");curHeroObs.remove("skill_level_reads");
        skillWalkActive=true;skillWalkSlot=0;skillWalkCount=EquipmentTable.combatSkillCount(curHeroNameRu);
        skillWalkLevels=new int[skillWalkCount];skillWalkCaps=new int[skillWalkCount];skillWalkReads=new JSONArray();
        // Read the already selected combat skill first (saves a tap), then the rest in order.
        int first=EquipmentTable.confirmedSelectedSkill(bm);if(first<0 || first>=skillWalkCount)first=0;
        skillWalkOrder=new int[skillWalkCount];skillWalkOrder[0]=first;
        for(int i=0,k=1;i<skillWalkCount;i++)if(i!=first)skillWalkOrder[k++]=i;
        resetSkillWalkSlot();
        return handleSkillWalk(bm,sr,seen,source);
    }

    private void resetSkillWalkSlot() {
        skillWalkTaps=skillWalkFramesSinceTap=skillWalkAttempts=skillWalkMatches=skillWalkNameBannerWaits=0;
        skillWalkPrevKey=null;skillWalkSources.clear();
    }

    /** Null when this frame may be used by the skill walk, otherwise the reason. */
    private String skillWalkFrameProblem(Bitmap bm,SceneUiCnn.SceneResult sr) {
        if(subPhase!=HeroSubPhase.HERO_SUBTABS || curHeroObs==null || curHeroNameRu==null)return "фаза осмотра";
        if(!("HERO_CARD_SKILL".equals(sr.scene) || "HERO_CARD_STARS".equals(sr.scene) || "HERO_CARD_LOCKED".equals(sr.scene)))
            return "сцена "+sr.scene;
        int[][] tabs=HeroScreen.tabs(bm);
        if(tabs==null || tabs.length<3 || HeroScreen.active(bm,tabs)!=2)return "активна не вкладка «Навык»";
        ensureSkillDiagnostic(bm,sr);
        // The hero was confirmed on arrival; per frame the walk only needs the same native
        // name (never another hero, never occluded). Strict .90 / scaled+portrait still wins.
        // (A conflicting native name returns before name320 is computed, so it never passes.)
        boolean notOccluded=!skillDiagnostic.optBoolean("name_occluded",true);
        boolean sameName=notOccluded && ((curHeroNameRu.equals(skillDiagnostic.optString("name_match",""))
                && skillDiagnostic.optDouble("name_confidence",0)>=.80)
            || (skillDiagnostic.optString("name_match","").isEmpty() && curHeroNameRu.equals(skillDiagnostic.optString("name320_match",""))
                && skillDiagnostic.optDouble("name320_confidence",0)>=.90));
        if(!skillDiagnostic.optBoolean("identity_confirmed",false) && !sameName)return "имя героя не подтверждено";
        return null;
    }

    /** Step 9 overlay veto budget: -1 = no overlay (budgets reset), 0 = exhausted, >0 = wait this long.
     * Every veto is kept; only the waiting differs. A scrolling banner (pixels or banner CNN) without
     * helper pixels uses the banner budget even when the system/helper CNN also fires: on 11.12 it
     * read the ticker itself as 0.58–0.96. Helper pixels or a system overlay alone keep six quick waits. */
    private long subTabOverlayBudget(SceneUiCnn.SceneResult sr, boolean opticalBanner) {
        boolean banner=opticalBanner || sr.flag("overlay_top_banner")>=.55f;
        boolean system=sr.helperOverlayDetected || sr.flag("overlay_system_or_helper")>=.55f;
        if(!banner && !system){subTabOverlayWaitRetries=0;subTabBannerWaitRetries=0;return -1L;}
        if(banner && !sr.helperOverlayDetected)
            return ++subTabBannerWaitRetries<=MAX_BANNER_WAITS ? BANNER_WAIT_MS : 0L;
        return ++subTabOverlayWaitRetries<=MAX_SUBTAB_OVERLAY_WAITS ? 450L : 0L;
    }

    private String subTabOverlayProgress(long waitMs) {
        return waitMs==BANNER_WAIT_MS ? "бегущий баннер игры, жду его ухода ("+subTabBannerWaitRetries+"/"+MAX_BANNER_WAITS+")"
            : "жду исчезновения ("+subTabOverlayWaitRetries+"/"+MAX_SUBTAB_OVERLAY_WAITS+")";
    }

    private PlannedAction handleSkillWalk(Bitmap bm,SceneUiCnn.SceneResult sr,String seen,String source) {
        boolean banner=RuTextOcrCnn.hasScrollingTopBanner(bm);
        long overlayWait=subTabOverlayBudget(sr,banner);
        if(overlayWait>=0) {
            skillWalkMatches=0;skillWalkPrevKey=null;
            if(overlayWait>0)return PlannedAction.waitFor(seen,
                "Шаг 9: навыки перекрыты баннером/панелью — "+subTabOverlayProgress(overlayWait),overlayWait);
            return abortSkillWalk(seen,"перекрытие не исчезло");
        }
        int slot=skillWalkOrder[skillWalkSlot];
        // Finding 34: a game ticker over the header hides the name (native OCR: occluded). That is
        // the same transient banner, not a missing skill: wait on the banner budget (bounded, no
        // tap, no read) without spending the eight skill frames. 13.12: Луи stopped after 8×450 ms.
        if(skillWalkNameOccluded(bm,sr)) {
            skillWalkMatches=0;skillWalkPrevKey=null;
            // Own counter: subTabOverlayBudget resets the banner counter whenever its detectors are silent.
            if(++skillWalkNameBannerWaits<=MAX_BANNER_WAITS)return PlannedAction.waitFor(seen,
                "Шаг 9: имя героя закрыто баннером игры — жду его ухода ("+skillWalkNameBannerWaits+"/"+MAX_BANNER_WAITS+")",BANNER_WAIT_MS);
            return abortSkillWalk(seen,"баннер над именем героя не ушёл");
        }
        if(++skillWalkAttempts>MAX_SKILL_WALK_FRAMES)
            return abortSkillWalk(seen,"навык "+(slot+1)+" не подтверждён за "+MAX_SKILL_WALK_FRAMES+" кадров");
        String problem=skillWalkFrameProblem(bm,sr);
        if(problem!=null) {
            skillWalkMatches=0;skillWalkPrevKey=null;skillWalkFramesSinceTap++;
            return PlannedAction.waitSettle(seen,"Шаг 9: жду экран навыков ("+problem+") ("+skillWalkAttempts+"/"+MAX_SKILL_WALK_FRAMES+")");
        }
        JSONObject audit=new JSONObject();
        int[] read=EquipmentTable.readSelectedSkillLevel(bm,audit);
        int selected=audit.optInt("selected_slot",-1);
        try {skillDiagnostic.put("skill_walk",new JSONObject().put("target_slot",slot+1).put("read",audit)
            .put("source",source==null?"":source).put("taps",skillWalkTaps));}catch(JSONException ignored){}
        if(read==null || read[0]!=slot) {
            skillWalkMatches=0;skillWalkPrevKey=null;
            // Tap once; tap again only if two later frames still show another icon.
            if(selected!=slot && (skillWalkTaps==0 || (skillWalkTaps==1 && skillWalkFramesSinceTap>=2)))
                return tapSkillWalkIcon(bm,sr,seen);
            skillWalkFramesSinceTap++;
            return PlannedAction.waitSettle(seen,"Шаг 9: жду выбор навыка "+(slot+1)+" и его описание ("
                +skillWalkAttempts+"/"+MAX_SKILL_WALK_FRAMES+")");
        }
        skillWalkFramesSinceTap++;
        // Re-reading one capture is not an independent observation.
        if(source==null || source.trim().isEmpty() || !skillWalkSources.add(source))
            return PlannedAction.waitSettle(seen,"Шаг 9: для навыка "+(slot+1)+" нужен новый независимый кадр");
        String key=read[1]+"/"+read[2];
        skillWalkMatches=key.equals(skillWalkPrevKey)?skillWalkMatches+1:1;skillWalkPrevKey=key;
        try {skillWalkReads.put(new JSONObject().put("slot",slot+1).put("level",read[1]).put("max",read[2])
            .put("frame",source).put("matching_observations",skillWalkMatches));}catch(JSONException ignored){}
        if(skillWalkMatches<2)return PlannedAction.waitSettle(seen,
            "Шаг 9: навык "+(slot+1)+": Lv."+key+" из описания; жду повторный кадр (1/2)");
        skillWalkLevels[slot]=read[1];skillWalkCaps[slot]=read[2];
        skillWalkSlot++;resetSkillWalkSlot();
        if(skillWalkSlot<skillWalkCount)return tapSkillWalkIcon(bm,sr,seen);
        return finishSkillWalk(bm,sr,seen);
    }

    /** Only on the active «Навык» tab of the card being walked, with the native name read as occluded. */
    private boolean skillWalkNameOccluded(Bitmap bm,SceneUiCnn.SceneResult sr) {
        if(subPhase!=HeroSubPhase.HERO_SUBTABS || curHeroObs==null || curHeroNameRu==null)return false;
        if(!("HERO_CARD_SKILL".equals(sr.scene) || "HERO_CARD_STARS".equals(sr.scene)))return false;
        int[][] tabs=HeroScreen.tabs(bm);
        if(tabs==null || tabs.length<3 || HeroScreen.active(bm,tabs)!=2)return false;
        ensureSkillDiagnostic(bm,sr);
        return skillDiagnostic.optBoolean("name_occluded",false) && !skillDiagnostic.optBoolean("identity_confirmed",false);
    }

    private PlannedAction tapSkillWalkIcon(Bitmap bm,SceneUiCnn.SceneResult sr,String seen) {
        int slot=skillWalkOrder[skillWalkSlot];
        float[] sq=EquipmentTable.skillIconSquare(bm,slot);
        if(sq==null)return abortSkillWalk(seen,"не найден значок навыка "+(slot+1));
        float[] c=skillTapPointClearOfDanger(sr,sq);
        boolean shifted=c!=null && c[2]>0f;
        if(c==null)c=new float[]{(sq[0]+sq[2])*.5f,(sq[1]+sq[3])*.5f,0f}; // safeTap below vetoes and stops
        skillWalkTaps++;skillWalkFramesSinceTap=0;
        int n=slot+1;
        return safeTap(sr,c[0],c[1],seen,"Шаг 9: выбираю навык "+n+" из "+skillWalkCount
            +", чтобы прочитать его уровень в описании"+(skillWalkTaps>1?" (повтор)":"")
            +(shifted?" (точка смещена внутри значка: запретная рамка сети задевает его центр)":""),"Значок навыка "+n);
    }

    /**
     * Находка 45 (14.12, 1.0.64, Бестар): сеть экранов ставит на арт героя ложную рамку «БМ» (p .47–.54), её край
     * с допуском задевает центр значка навыка 3 — ВЕТО и стоп, хотя значок свободен. Запретные зоны не ослабляются:
     * ищется точка внутри центральных 60% найденного квадрата значка, вне ВСЕХ запретных рамок; ближайшая к центру.
     * {x,y,shifted(0/1)} или null, если такой точки нет (тогда safeTap остановит обход, как раньше).
     */
    static float[] skillTapPointClearOfDanger(SceneUiCnn.SceneResult sr,float[] sq) {
        float cx=(sq[0]+sq[2])*.5f, cy=(sq[1]+sq[3])*.5f, w=sq[2]-sq[0], h=sq[3]-sq[1];
        if(!sr.isTapInsideDangerZone(cx,cy))return new float[]{cx,cy,0f};
        float[] best=null;float bestD=Float.MAX_VALUE;
        for(int i=-3;i<=3;i++)for(int j=-3;j<=3;j++){
            float x=cx+i*.1f*w, y=cy+j*.1f*h, d=(x-cx)*(x-cx)/(w*w)+(y-cy)*(y-cy)/(h*h);
            if(d<bestD && !sr.isTapInsideDangerZone(x,y)){best=new float[]{x,y,1f};bestD=d;}
        }
        return best;
    }

    private PlannedAction finishSkillWalk(Bitmap bm,SceneUiCnn.SceneResult sr,String seen) {
        JSONObject skills=EquipmentTable.skillsFromSelectedDescriptions(bm,curHeroNameRu,curHeroHasExclWeapon,skillWalkLevels,skillWalkCaps);
        if(skills==null)return abortSkillWalk(seen,"уровни из описаний несовместимы");
        try {
            curHeroObs.put("skills",skills).put("skill_reader_revision",SKILL_READER_REVISION).put("skill_level_reads",skillWalkReads);
            if(!curHeroObs.has("skill_tab_confirmation"))curHeroObs.put("skill_tab_confirmation",new JSONObject()
                .put("method","selected_description_each_skill").put("confirmed_tab","HERO_CARD_SKILL")
                .put("observed_scene",sr.scene).put("scene_confidence",sr.sceneConfidence));
            curHeroObs.remove("skill_revalidation_required");
        }catch(JSONException e){return abortSkillWalk(seen,"ошибка сохранения");}
        if(!hasCompleteSkills(curHeroObs))return abortSkillWalk(seen,"неполные навыки");
        skillWalkActive=false;heroSkillsObserved=true;
        int[][] tabs=HeroScreen.tabs(bm);int tabCount=heroTabCount(tabs,true);
        if(tabCount<0)return PlannedAction.stop(seen,"Шаг 9: у UR-героя «"+curHeroNameRu
            +"» не прочитано число нижних вкладок — не могу проверить «Пробуждение»; стоп без записи");
        int target=tabCount>3?3:0;
        subTabCursor=3;pendingHeroTab=target;pendingTabX=tabCenterNormX(bm,tabs,target,tabCount);subTabWaitRetries=subTabTapRetries=0;
        return safeTap(sr,pendingTabX,.968f,seen,"Шаг 9: уровни всех навыков прочитаны из описаний "+skills.optJSONArray("levels")
            +"; переключаюсь на «"+heroTabLabel(target)+"»","Вкладка «"+heroTabLabel(target)+"»");
    }

    private PlannedAction abortSkillWalk(String seen,String why) {
        skillWalkActive=false;
        if(curHeroObs!=null)try {curHeroObs.remove("skills");curHeroObs.remove("skill_reader_revision");
            if(skillWalkReads!=null)curHeroObs.put("skill_level_reads",skillWalkReads);
            curHeroObs.put("inspection_complete",false);}
        catch(JSONException ignored){}
        return PlannedAction.stop(seen,"Шаг 9: уровни навыков не подтверждены: "+why+" — стоп без записи");
    }

    boolean skillWalkInProgress() { return skillWalkActive; }

    // Diagnostic-only snapshot: never a verified hero/profile write, including STOP.
    JSONObject currentSkillDiagnostic() {
        if(skillDiagnostic==null)return null;
        try{return new JSONObject(skillDiagnostic.toString());}catch(JSONException ignored){return null;}
    }

    private void ensureSkillDiagnostic(Bitmap bm, SceneUiCnn.SceneResult sr) {
        if(skillDiagnostic!=null)return;
        skillDiagnostic=EquipmentTable.skillReadAudit(bm,ocrCnn,curHeroNameRu);
        try {
            skillDiagnostic.put("observed_scene",sr.scene).put("scene_confidence",sr.sceneConfidence)
                .put("expected_hero",curHeroNameRu).put("identity_confirmed",false)
                .put("pending_tab",pendingHeroTab).put("sub_phase",subPhase.name())
                .put("blocking_error",sr.hasBlockingErrorModal()).put("helper_overlay",sr.helperOverlayDetected)
                .put("system_overlay",sr.flag("overlay_system_or_helper")).put("top_banner",sr.flag("overlay_top_banner"));
            RuTextOcrCnn.HeroNameRead n=ocrCnn.readHeroName(bm);
            skillDiagnostic.put("name_raw",n.rawText).put("name_confidence",n.confidence)
                .put("name_match",n.matchedHeroRu==null?"":n.matchedHeroRu).put("name_occluded",n.occludedByBanner);
            if(n.occludedByBanner || (n.matchedHeroRu!=null && !n.matchedHeroRu.equals(curHeroNameRu))) {
                skillDiagnostic.put("identity_reason","occluded_or_conflicting_native_name");return;
            }
            if(curHeroNameRu!=null && curHeroNameRu.equals(n.matchedHeroRu) && n.confidence>=.90f) {
                skillDiagnostic.put("identity_confirmed",true).put("identity_reason","native_name");return;
            }
            // A second optical scale, NOT a relaxed lexicon/identity threshold.
            // Unknown text is not replaced by the expected hero: scaled OCR AND
            // a fresh high-confidence portrait must independently name that hero.
            Bitmap small=Bitmap.createScaledBitmap(bm,320,Math.round(bm.getHeight()*320f/bm.getWidth()),true);
            try {
                RuTextOcrCnn.HeroNameRead alt=ocrCnn.readHeroName(small);
                HeroIdCnn.HeroMatch pm=heroCnn.identifyPersonalCard(bm);
                skillDiagnostic.put("name320_raw",alt.rawText).put("name320_confidence",alt.confidence)
                    .put("name320_match",alt.matchedHeroRu==null?"":alt.matchedHeroRu)
                    .put("portrait_name",pm.nameRu).put("portrait_confidence",pm.confidence).put("portrait_margin",pm.margin);
                boolean ok=!alt.occludedByBanner && curHeroNameRu!=null && curHeroNameRu.equals(alt.matchedHeroRu)
                    && alt.confidence>=.90f && curHeroNameRu.equals(pm.nameRu) && pm.confidence>=.92f && pm.margin>=.20f;
                skillDiagnostic.put("identity_confirmed",ok).put("identity_reason",ok?"scaled_name_and_fresh_portrait":"identity_unconfirmed");
            }finally{small.recycle();}
        }catch(JSONException ignored){}
    }

    private boolean lowConfidenceSkillCandidate(Bitmap bm, SceneUiCnn.SceneResult sr) {
        return enteredThroughRoster && !returningToWorld && !skillWalkActive
            && subPhase==HeroSubPhase.HERO_SUBTABS && pendingHeroTab==2
            && curHeroObs!=null && curHeroCode!=null && hasVerifiedStatSums(curHeroObs)
            && skillFrameSource!=null && !skillFrameSource.trim().isEmpty()
            && onlySkillStarsResolutionConflict(sr.inputTrace)
            && sr.sceneConfidence>=0f && sr.sceneConfidence<.55f
            && ("HERO_CARD_SKILL".equals(sr.scene) || "HERO_CARD_STARS".equals(sr.scene))
            && !sr.hasBlockingErrorModal() && !sr.helperOverlayDetected
            && sr.flag("overlay_system_or_helper")<.55f && sr.flag("overlay_top_banner")<.55f
            && !RuTextOcrCnn.hasScrollingTopBanner(bm) && corroboratedSkillTab(bm,sr)!=null;
    }

    private boolean lowConfidenceAwakenCandidate(Bitmap bm, SceneUiCnn.SceneResult sr) {
        return enteredThroughRoster && !returningToWorld && !skillWalkActive
            && subPhase==HeroSubPhase.HERO_SUBTABS && pendingHeroTab==3
            && curHeroObs!=null && curHeroCode!=null
            && onlyResolutionConflict(sr.inputTrace, "HERO_CARD_STATS@", "HERO_CARD_AWAKEN@")
            && sr.sceneConfidence>=0f && sr.sceneConfidence<.55f
            && corroboratedAwakenTab(bm,sr)!=null;
    }

    private static boolean onlySkillStarsResolutionConflict(String trace) {
        return onlyResolutionConflict(trace, "HERO_CARD_STARS@", "HERO_CARD_SKILL@");
    }

    private static boolean onlyResolutionConflict(String trace, String sceneA, String sceneB) {
        // Restrict the exception to all three actually evaluated scenes. A dialog,
        // UNKNOWN, LOCKED, missing pass or safety veto is never overridden. (Frames
        // inside an already started skill walk use their own structural gate.)
        if(trace==null)return false;
        String[] parts=trace.split(";",-1);
        if(parts.length!=4 || !"no_agreement".equals(parts[3]))return false;
        String[] prefix={"96x128:","144x192:","192x256:"};
        for(int i=0;i<3;i++) {
            if(!parts[i].startsWith(prefix[i]))return false;
            String value=parts[i].substring(prefix[i].length());
            if(!(value.startsWith(sceneA) || value.startsWith(sceneB)))return false;
            try {float p=Float.parseFloat(value.substring(value.indexOf('@')+1));
                if(!(p>=0f && p<=1f))return false;
            }catch(NumberFormatException e){return false;}
        }
        return true;
    }

    private String corroboratedSkillTab(Bitmap bm, SceneUiCnn.SceneResult sr) {
        // Only skill-card confusions; strong LOCKED remains exclusively a boundary candidate.
        if(pendingHeroTab!=2 || !("HERO_CARD_SKILL".equals(sr.scene) || "HERO_CARD_STARS".equals(sr.scene)
                || ("HERO_CARD_LOCKED".equals(sr.scene) && sr.sceneConfidence<.90f)) || sr.sceneConfidence<0f
                || sr.hasBlockingErrorModal() || sr.helperOverlayDetected
                || sr.flag("overlay_system_or_helper")>=.55f || sr.flag("overlay_top_banner")>=.55f
                || curHeroNameRu==null || curHeroNameRu.isEmpty())return null;
        ensureSkillDiagnostic(bm,sr);
        if(!skillDiagnostic.optBoolean("identity_confirmed",false))return null;
        // Structural proof of the open «Навык» tab, not badge numbers: the active bottom
        // tab, exactly one framed skill icon and its description Lv/max read at two scales.
        JSONObject why=new JSONObject();
        int[] read=EquipmentTable.readSelectedSkillLevel(bm,why);
        String evidence=read==null?null:read[0]+":"+read[1]+"/"+read[2];
        try {skillDiagnostic.put("tab_evidence",evidence==null?"":evidence)
            .put("evidence_reason",evidence==null?"tab_selection_or_description_unconfirmed":"positive_tab_evidence")
            .put("tab_evidence_detail",why);}catch(JSONException ignored){}
        return evidence==null ? null : curHeroNameRu+":"+evidence;
    }

    private void resetAwakenEvidence() {
        awakenEvidenceFrames=0;awakenEvidenceAttempts=0;previousAwakenEvidence=null;
    }

    /** Находка 43 (14.12, 1.0.63, 16:9): вкладка «Пробуждение» героя, который ещё не пробуждён (Шэдоу:
     * «Lv.0», «Требуется герой 10★», слоты под замками), модели сцен не встречалась — все кадры читались как
     * HERO_CARD_STATS p .64–.71 без согласия масштабов, и обход останавливался на каждом прогоне. Открытая
     * вкладка доказывается не нейросетью, а двумя пиксельными признаками сразу: подсвечена именно 4-я нижняя
     * кнопка из четырёх, и в панели пробуждения читается «Lv.N». На вкладках «Характеристики»/«Звёзды»/«Навык»
     * панели нет (чтение -1), а активна другая кнопка. Только путаница с карточкой героя (STATS/AWAKEN), без
     * перекрытий; ошибка, диалог, UNKNOWN и прочие сцены по-прежнему останавливают обход. */
    private String corroboratedAwakenTab(Bitmap bm, SceneUiCnn.SceneResult sr) {
        if(pendingHeroTab!=3 || !("HERO_CARD_STATS".equals(sr.scene) || "HERO_CARD_AWAKEN".equals(sr.scene))
                || sr.sceneConfidence<0f || sr.hasBlockingErrorModal() || sr.helperOverlayDetected
                || sr.flag("overlay_system_or_helper")>=.55f || sr.flag("overlay_top_banner")>=.55f
                || RuTextOcrCnn.hasScrollingTopBanner(bm) || curHeroNameRu==null || curHeroNameRu.isEmpty())return null;
        int[][] tabs=HeroScreen.tabs(bm);
        if(tabs==null || tabs.length!=4 || HeroScreen.active(bm,tabs)!=3)return null;
        int lv=EquipmentTable.readHeroAwakenLevel(bm);
        return lv<0 ? null : curHeroNameRu+":awaken_lv"+lv;
    }

    /** The model's own verdict is kept verbatim (exact float and the unchanged 0.75 threshold) — the structural
     * proof never pretends the network was confident. */
    private static String awakenModelNote(SceneUiCnn.SceneResult sr) {
        return " (модель: "+sr.scene+" p="+Float.toString(sr.sceneConfidence)+", порог 0.75 не снижен)";
    }

    private PlannedAction handleHeroSubTabs(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        boolean opticalBanner=RuTextOcrCnn.hasScrollingTopBanner(bm);
        long overlayWait=subTabOverlayBudget(sr,opticalBanner);
        if(overlayWait>=0) {
            // Keep every veto and its budget. Report the actual independent source,
            // rather than hiding a neural system-overlay false positive as a banner.
            String overlayEvidence=" [helper_pixels="+sr.helperOverlayDetected
                +", system_helper_cnn="+Float.toString(sr.flag("overlay_system_or_helper"))
                +", top_banner_cnn="+Float.toString(sr.flag("overlay_top_banner"))
                +", scrolling_banner_pixels="+opticalBanner+"]";
            skillEvidenceFrames=0;previousSkillEvidence=null;awakenEvidenceFrames=0;previousAwakenEvidence=null;
            if(overlayWait>0)return PlannedAction.waitFor(seen,
                "Шаг 9: вкладку перекрывает баннер/системная панель — "+subTabOverlayProgress(overlayWait)+overlayEvidence,overlayWait);
            return PlannedAction.stop(seen,"Шаг 9: перекрытие не исчезло — вкладку и данные не принимаю"+overlayEvidence);
        }
        if (!("HERO_CARD_STATS".equals(sr.scene) || "HERO_CARD_STARS".equals(sr.scene)
                || "HERO_CARD_SKILL".equals(sr.scene) || "HERO_CARD_AWAKEN".equals(sr.scene)
                || ("HERO_CARD_LOCKED".equals(sr.scene) && corroboratedSkillTab(bm,sr)!=null))) {
            return PlannedAction.stop(seen, "Неожиданная сцена при обходе нижних вкладок героя: " + sr.scene + " — стоп");
        }
        boolean independentSkill=false, independentAwaken=false;
        String awakenEvidence=null;
        // A dispatched gesture is NOT proof of arrival. Keep the cursor until the expected tab is observed.
        if (pendingHeroTab >= 0) {
            if(pendingHeroTab==2)ensureSkillDiagnostic(bm,sr);
            String expected = heroTabScene(pendingHeroTab);
            String evidence=(!expected.equals(sr.scene) || sr.sceneConfidence<.75f) ? corroboratedSkillTab(bm,sr) : null;
            if(evidence!=null) {
                if(++skillEvidenceAttempts>4)return PlannedAction.stop(seen,
                    "Шаг 9: не получены два совпадающих чтения навыков за ограниченное число кадров — стоп без записи");
                // Resizing/re-reading one capture is not an independent observation.
                // The bounded retry counter above also prevents duplicate-source loops.
                if(skillFrameSource==null || skillFrameSource.trim().isEmpty()
                        || !skillEvidenceSources.add(skillFrameSource)) {
                    skillEvidenceFrames=0; previousSkillEvidence=null;
                    return PlannedAction.waitSettle(seen,"Шаг 9: нужен новый независимый кадр навыка");
                }
                // Two matching observations: active tab, same OCR identity, one framed
                // icon and its description Lv/max at two scales. No fake p=0.75.
                skillEvidenceFrames=evidence.equals(previousSkillEvidence) ? skillEvidenceFrames+1 : 1;
                previousSkillEvidence=evidence;
                if(skillEvidenceFrames<2)return PlannedAction.waitSettle(seen,
                    "Шаг 9: вкладка «Навык» подтверждена рамкой значка и описанием; жду повторного кадра (1/2)");
                independentSkill=true;
            } else skillEvidenceFrames=0;
            awakenEvidence=(!expected.equals(sr.scene) || sr.sceneConfidence<.75f) ? corroboratedAwakenTab(bm,sr) : null;
            if(awakenEvidence!=null) {
                if(++awakenEvidenceAttempts>4)return PlannedAction.stop(seen,
                    "Шаг 9: не получены два совпадающих подтверждения вкладки «Пробуждение» за ограниченное число кадров — стоп без отметки полноты"
                    +awakenModelNote(sr));
                // A re-read of the same capture is not a second observation.
                if(skillFrameSource==null || skillFrameSource.trim().isEmpty()
                        || !awakenEvidenceSources.add(skillFrameSource)) {
                    awakenEvidenceFrames=0; previousAwakenEvidence=null;
                    return PlannedAction.waitSettle(seen,"Шаг 9: нужен новый независимый кадр вкладки «Пробуждение»"+awakenModelNote(sr));
                }
                awakenEvidenceFrames=awakenEvidence.equals(previousAwakenEvidence) ? awakenEvidenceFrames+1 : 1;
                previousAwakenEvidence=awakenEvidence;
                if(awakenEvidenceFrames<2)return PlannedAction.waitSettle(seen,
                    "Шаг 9: вкладка «Пробуждение» подтверждена активной кнопкой и панелью «Lv.N»; жду повторного кадра (1/2)"
                    +awakenModelNote(sr));
                independentAwaken=true;
            } else awakenEvidenceFrames=0;
            if ((!expected.equals(sr.scene) || sr.sceneConfidence < 0.75f) && !independentSkill && !independentAwaken) {
                String confirmationIssue = !expected.equals(sr.scene)
                    ? "ожидалась сцена " + expected + ", получена " + sr.scene
                    : "уверенность p=" + Float.toString(sr.sceneConfidence) + " ниже порога 0.75";
                if (++subTabWaitRetries <= 2) {
                    return PlannedAction.waitSettle(seen, "Шаг 9: жду подтверждения вкладки «"
                        + heroTabLabel(pendingHeroTab) + "» (" + subTabWaitRetries + "/2): " + confirmationIssue);
                }
                if (subTabTapRetries == 0 && sr.sceneConfidence >= 0.75f) {
                    subTabTapRetries++;
                    subTabWaitRetries = 0;
                    return safeTap(sr, pendingTabX, 0.968f, seen,
                        "Шаг 9: ожидаемая вкладка не открылась — повторяю безопасное переключение (1/1)",
                        "Вкладка «" + heroTabLabel(pendingHeroTab) + "»");
                }
                return PlannedAction.stop(seen, "Шаг 9: не подтверждена вкладка «"
                    + heroTabLabel(pendingHeroTab) + "»: " + confirmationIssue + " — стоп без отметки полноты");
            }
            if(independentSkill && curHeroObs!=null)try {
                curHeroObs.put("skill_tab_confirmation",new JSONObject()
                    .put("method","two_frames_active_tab_identity_selected_description")
                    .put("observed_scene",sr.scene).put("confirmed_tab","HERO_CARD_SKILL")
                    .put("scene_confidence",sr.sceneConfidence).put("scene_threshold",.75f)
                    .put("matching_observations",skillEvidenceFrames).put("evidence",evidence));
            } catch(JSONException ignored) {}
            if(independentAwaken && curHeroObs!=null)try {
                curHeroObs.put("awaken_tab_confirmation",new JSONObject()
                    .put("method","two_frames_active_fourth_tab_and_awaken_level_panel")
                    .put("observed_scene",sr.scene).put("confirmed_tab","HERO_CARD_AWAKEN")
                    .put("scene_confidence",sr.sceneConfidence).put("scene_threshold",.75f)
                    .put("matching_observations",awakenEvidenceFrames).put("evidence",awakenEvidence));
            } catch(JSONException ignored) {}
            skillEvidenceFrames=0;
            skillEvidenceAttempts=0;
            resetAwakenEvidence();
            int arrived = pendingHeroTab;
            if (arrived == 3) curHeroAwakenTabVisited = true;
            pendingHeroTab = -1;
            subTabWaitRetries = subTabTapRetries = 0;
            if (arrived == 0) {
                subPhase = HeroSubPhase.NEXT_HERO;
                return handleAdvanceNextHero(bm, sr, seen);
            }
            subTabCursor = arrived + 1;
        }
        // Keep original CNN result for diagnostics and tap danger zones. Only the
        // independently verified tab selects the skill reader, not the misclassified stars reader.
        if ("HERO_CARD_STARS".equals(sr.scene) && !independentSkill) {
            recordSubTabLines(bm, "stars");
        } else if ("HERO_CARD_SKILL".equals(sr.scene) || independentSkill) {
            recordSubTabLines(bm, "skill");
            // Badge numbers are no longer a level source: select every combat skill
            // and read its level from its own description.
            if(curHeroObs!=null)try {curHeroObs.put("skill_read_audit",EquipmentTable.skillReadAudit(bm,ocrCnn,curHeroNameRu));}catch(JSONException ignored) {}
            return startSkillWalk(bm,sr,seen,skillFrameSource);
        } else if ("HERO_CARD_AWAKEN".equals(sr.scene) || independentAwaken) {
            recordSubTabLines(bm, "awaken");
            recordHeroAwakenTab(bm);
        }

        int[][] tabs = HeroScreen.tabs(bm);
        // «Звёзды»/«Навык» выбираются одинаково при 3 и 4 вкладках; число решает только после «Навыка».
        int tabCount = heroTabCount(tabs, subTabCursor >= 3);
        if (tabCount < 0) return PlannedAction.stop(seen, "Шаг 9: у UR-героя «" + curHeroNameRu
            + "» не прочитано число нижних вкладок — не могу проверить «Пробуждение»; стоп без записи");
        int target = subTabCursor < tabCount ? subTabCursor : 0;
        pendingHeroTab = target;
        pendingTabX = tabCenterNormX(bm, tabs, target, tabCount);
        subTabWaitRetries = subTabTapRetries = 0;
        return safeTap(sr, pendingTabX, 0.968f, seen,
            "Шаг 9: переключаюсь на нижнюю вкладку «" + heroTabLabel(target) + "» героя «" + curHeroNameRu + "»",
            "Вкладка «" + heroTabLabel(target) + "»");
    }

    private PlannedAction handleAdvanceNextHero(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        if (!"HERO_CARD_STATS".equals(sr.scene)) {
            return ensureHeroStatsTab(bm, sr, seen);
        }
        if (!hasVerifiedStatSums(curHeroObs))
            return rejectStatRead(sr, seen, "Осмотр героя не содержит подтверждённых сумм характеристик");
        if (!heroSkillsObserved || !hasCompleteSkills(curHeroObs)) {
            return PlannedAction.stop(seen, "Осмотр героя неполный: навыки или суммы характеристик не подтверждены — стоп без записи в кэш");
        }
        if (!curHeroAllEquipSlotsVerified) {
            return PlannedAction.stop(seen, "Осмотр героя неполный: снаряжение не подтверждено — стоп без полной записи");
        }
        if (curHeroObs != null) {
            try {
                curHeroObs.put("inspection_complete", true);
            } catch (JSONException ignored) {
            }
        }
        putUrAwakenStatus();
        persistCompletedHeroInCache();

        JSONObject finishedHero = curHeroObs;
        String finishedCode = curHeroCode;
        String finishedName = curHeroNameRu;
        PlannedAction next = safeNextHeroTap(bm,sr,seen,
            "Шаг 10: осмотр героя «" + finishedName + "» завершён; перехожу к следующему герою по правой стрелке «>»");
        if (ACT_TAP.equals(next.kind)) {
            if (finishedCode != null) {
                visitedHeroCodes.add(finishedCode);
                lastFinishedHeroCode = finishedCode;
            }
            resetHeroState();
        }
        return next.withCompletedHero(finishedHero);
    }

    private void persistCompletedHeroInCache() {
        if (statReadRejected) return;
        if (verifiedEquipCache == null || !curHeroAllEquipSlotsVerified
                || curHeroCode == null || curHeroBm == null || curHeroBm.isEmpty()
                || curHeroSlotEquipped == null || curHeroSlotSigs == null || curHeroSlotBadgeLevels == null) {
            return;
        }
        try {
            verifiedEquipCache.putVerifiedHero(
                curHeroCode, curHeroBm, curHeroLevel,
                curHeroSlotEquipped, curHeroSlotSigs, curHeroSlotBadgeLevels,
                curHeroHasExclWeapon, curHeroExclWeaponSig, curHeroObs
            );
        } catch (Exception ignored) {
        }
    }

    private PlannedAction ensureHeroStatsTab(Bitmap bm, SceneUiCnn.SceneResult sr, String seen) {
        // Callers reach here for ANY scene other than HERO_CARD_STATS. Without a hero card there
        // is no tab bar: on CITY/WORLD_MAP the fixed y=0.968 lands on the HUD navigation buttons.
        if ("CITY".equals(sr.scene) || "WORLD_MAP".equals(sr.scene) || "HERO_LIST".equals(sr.scene)) {
            return PlannedAction.stop(seen, "Карточка героя закрылась посреди осмотра (" + sr.scene
                + ") — нажатие вкладки «Характеристики» по координатам запрещено, стоп без записи");
        }
        int[][] tabs = HeroScreen.tabs(bm);
        float tx = tabCenterNormX(bm, tabs, 0);
        return safeTap(sr, tx, 0.968f, seen, "Переключаю карточку героя на первую вкладку «Характеристики»", "Вкладка «Характеристики»");
    }

    /** Безопасно закрывает случайно оставшееся/открытое окно STAT_POPUP тапом в нейтральный центр портрета (0.50, 0.25). */
    private PlannedAction dismissUnexpectedStatPopup(SceneUiCnn.SceneResult sr, String seen, String contextMsg) {
        float tx = 0.50f, ty = 0.25f;
        if (sr != null && sr.isTapInsideDangerZone(tx, ty)) {
            tx = 0.28f;
            ty = 0.18f;
        }
        return safeTap(sr, tx, ty, seen,
            contextMsg + " — закрываю касанием нейтральной области (" + unexpectedPopupDismissRetries + "/2)",
            "Закрытие подсказки стата (нейтральная область)");
    }

    private PlannedAction retryNextHeroTransition(Bitmap bm, SceneUiCnn.SceneResult sr, String seen, String name) {
        float[] arrow = HeroScreen.nextButton(bm);
        if (arrow == null) {
            // A CNN box or remembered coordinate alone is not optical confirmation.
            if (++nextHeroRetries <= 2) return PlannedAction.waitSettle(seen,
                "Жду появления подтверждённой стрелки следующего героя (" + nextHeroRetries + "/2)");
            return PlannedAction.stop(seen,
                "Стрелка следующего героя не подтверждена — слепой переход и вывод о границе запрещены");
        }
        if (++nextHeroRetries <= MAX_NEXT_HERO_RETRIES) {
            if (nextHeroRetries == 2 || nextHeroRetries == 4) return PlannedAction.waitSettle(seen,
                "Жду завершения переключения с карточки «" + name + "» (" + nextHeroRetries + "/" + MAX_NEXT_HERO_RETRIES + ")");
            return safeTap(sr,arrow[0],arrow[1],seen,
                "После стрелки «>» осталась карточка «" + name + "» — повторяю переход (" + nextHeroRetries + "/" + MAX_NEXT_HERO_RETRIES + ")",
                "Стрелка следующего героя «>»");
        }
        return PlannedAction.stop(seen,
            "Стрелка «>» остаётся на карточке «" + name + "», но игра не переключила героя после повторов — стоп (ложное завершение заблокировано)");
    }

    /** Next-hero navigation is never authorized by a fixed coordinate. */
    private PlannedAction safeNextHeroTap(Bitmap bm, SceneUiCnn.SceneResult sr, String seen, String reason) {
        float[] arrow = HeroScreen.nextButton(bm);
        if (arrow == null) return PlannedAction.stop(seen,
            "Правая стрелка следующего героя не подтверждена — слепое нажатие запрещено; граница не установлена");
        return safeTap(sr, arrow[0], arrow[1], seen, reason, "Стрелка следующего героя «>»");
    }

    private PlannedAction safeTap(SceneUiCnn.SceneResult sr, float tx, float ty,
                                  String seen, String reason, String target) {
        if (Float.isNaN(tx) || Float.isInfinite(tx) || Float.isNaN(ty) || Float.isInfinite(ty)
                || tx < 0.01f || tx > 0.99f || ty < 0.008f || ty > 0.995f) {
            return PlannedAction.stop(seen, "Координаты нажатия вне допустимых границ экрана (" + fmt2(tx) + ", " + fmt2(ty) + ") — стоп");
        }
        if (sr.isTapInsideDangerZone(tx, ty)) {
            return PlannedAction.stop(seen, "Запланированное нажатие («" + target + "» в " + fmt2(tx) + ", " + fmt2(ty) + ") попадает в запретную зону траты ресурсов/БМ — ВЕТО и стоп");
        }
        // Дополнительная геометрическая блокировка кнопки прокачки/получения на карточках и в диалогах
        boolean isCityOrMap = "CITY".equals(sr.scene) || "WORLD_MAP".equals(sr.scene);
        if (!isCityOrMap && tx >= 0.16f && tx <= 0.84f && ty >= 0.815f && ty <= 0.895f) {
            return PlannedAction.stop(seen, "Геометрический предохранитель заблокировал нажатие в зону нижней кнопки траты (" + fmt2(tx) + ", " + fmt2(ty) + ")");
        }
        return PlannedAction.tap(tx, ty, seen, reason, target);
    }

    private void commitCurrentSlotToVerifiedCache() {
        if (statReadRejected) return;
        if (curHeroCode == null || equipSlotIndex < 0 || equipSlotIndex >= 4 || curSlotSig == null) return;
        String slotKey = SLOT_KEYS[equipSlotIndex];
        try {
            if (curHeroObs != null) {
                curHeroObs.getJSONObject("equipment_slots").put(slotKey, curSlotDetails);
            }
            String normLv = VerifiedEquipmentCache.normalizeBadgeLevel(curSlotBadgeLevel);
            if (curHeroSlotEquipped != null && curHeroSlotSigs != null && curHeroSlotBadgeLevels != null) {
                curHeroSlotEquipped[equipSlotIndex] = true;
                curHeroSlotSigs[equipSlotIndex] = curSlotSig;
                curHeroSlotBadgeLevels[equipSlotIndex] = normLv;
            }
            if (verifiedEquipCache != null && curSlotUpgradeOk && curSlotBaseStatsOk && curSlotPromoteOk
                    && !normLv.isEmpty()) {
                verifiedEquipCache.putVerifiedSlot(
                    curHeroCode, slotKey, curSlotSig, normLv,
                    curSlotObservationId, curSlotDetails,
                    curSlotUpgradeOk, curSlotBaseStatsOk, curSlotPromoteOk
                );
            }
        } catch (Exception ignored) {
        }
    }

    JSONObject currentPartialHeroRecord() {
        return curHeroObs;
    }

    private void resetHeroState() {
        statReadRejected=false;statSkipNeedsOwnershipProof=false;statSkipRecoveryAttempts=0;statSkipLastSource=null;
        subTabOverlayWaitRetries=0;subTabBannerWaitRetries=0;identityBannerWaits=0;
        skillWalkActive=false;skillWalkSlot=skillWalkCount=0;skillWalkLevels=skillWalkCaps=skillWalkOrder=null;skillWalkReads=null;resetSkillWalkSlot();
        portraitLoadRetries=0;
        skillEvidenceFrames=0;
        previousSkillEvidence=null;
        skillEvidenceAttempts=0; skillEvidenceSources.clear();
        resetAwakenEvidence(); awakenEvidenceSources.clear();
        subPhase = HeroSubPhase.SUMMARY_AND_ID;
        curHeroCode = null;
        curHeroId = 0;
        curHeroNameRu = null;
        curHeroRarity = null;
        curHeroCardRarity = null;
        curHeroBm = null;
        curHeroLevel = null;
        curHeroObs = null;
        curHeroSlotEquipped = null;
        curHeroSlotSigs = null;
        curHeroSlotBadgeLevels = null;
        curHeroHasExclWeapon = false;
        curHeroExclWeaponSig = null;
        curHeroTabCount = -1;
        curHeroAwakenTabVisited = false;
        exclSlotRecheckWaits = 0;
        curHeroAllEquipSlotsVerified = false;
        statPopupIndex = 0;
        java.util.Arrays.fill(statPopupDone, false);
        java.util.Arrays.fill(cardStatTotals, -1L);
        statPopupOpen = false;
        statPopupCloseRetries = 0;
        statPopupOpenWaitRetries = 0;
        statPopupOcclusionRetries = 0;
        lastStatTapX = 0f;
        lastStatTapY = 0f;
        chartScrollCount = 0;
        chartRecoveryAttempts = 0;
        squadReadRetries = 0;
        chartOpenWaitRetries = 0;
        chartToastWaitRetries = 0;
        chartCloseRetries = 0;
        lastChartTapX = 0f;
        lastChartTapY = 0f;
        chartScrollDown = true;
        chartRewoundFromMiddle = false;
        prevChartBottomFp = null;
        exclWeaponOpenWaitRetries = 0;
        exclWeaponCloseRetries = 0;
        equipDialogOpenWaitRetries = 0;
        equipDialogCloseRetries = 0;
        unexpectedPopupDismissRetries = 0;
        carouselFadeWaitRetries = 0;
        equipSlotIndex = 0;
        curEquipSlotBoxes = null;
        curHeroSlotDone = null;
        curHeroIconReads = null;
        curHeroDialogResolved = null;
        curHeroSlotFromCache = null;
        curHeroEquipCacheRejected = false;
        curHeroDialogsOpenedCount = 0;
        curSlotSig = null;
        curSlotBadgeLevel = "";
        curSlotIconPng = null;
        curSlotDetails = null;
        curSlotObservationId = null;
        curSlotUpgradeOk = false;
        curSlotBaseStatsOk = false;
        curSlotPromoteOk = false;
        subTabCursor = 1;
        pendingHeroTab = -1;
        subTabWaitRetries = subTabTapRetries = 0;
        heroSkillsObserved = false;
    }

    private boolean verifySameHeroOnCard(Bitmap bm) {
        if (curHeroCode == null) return false;
        HeroIdCnn.HeroMatch pm = heroCnn.identifyPersonalCard(bm);
        if (pm.classIdx > 0 && pm.confidence >= 0.85f) {
            return curHeroCode.equals(HeroIdCnn.HERO_CODES[pm.classIdx]);
        }
        RuTextOcrCnn.HeroNameRead nr = ocrCnn.readHeroName(bm);
        if (!nr.occludedByBanner && nr.heroClassIdx > 0 && nr.confidence >= 0.85f) {
            return curHeroCode.equals(HeroIdCnn.HERO_CODES[nr.heroClassIdx]);
        }
        return false;
    }

    /**
     * Распознаёт полупрозрачный всплывающий тост сундука альянса («Получен сундук с припасами...»)
     * поверх ледяного поля таблицы HERO_STATS_DIALOG в зоне y=[0.26..0.52], x=[0.15..0.85].
     */
    static boolean isChartToastOccluded(Bitmap bm) {
        if (bm == null) return false;
        int w = bm.getWidth(), h = bm.getHeight();
        if (w < 64 || h < 64) return false;
        int y0 = Math.max(0, Math.round(0.26f * h));
        int y1 = Math.min(h, Math.max(y0 + 8, Math.round(0.52f * h)));
        int x0 = Math.max(0, Math.round(0.15f * w));
        int x1 = Math.min(w, Math.max(x0 + 8, Math.round(0.85f * w)));
        int sw = x1 - x0, sh = y1 - y0;
        int[] px = new int[sw * sh];
        bm.getPixels(px, 0, sw, x0, y0, sw, sh);
        int minWarmCols = Math.max(4, Math.round(0.45f * sw));
        int warmRows = 0;
        for (int r = 0; r < sh; r++) {
            int ro = r * sw;
            int cnt = 0;
            for (int c = 0; c < sw; c++) {
                int rgb = px[ro + c];
                int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                if (R >= 95 && R <= 225 && R >= B + 6 && G >= B - 4) {
                    cnt++;
                }
            }
            if (cnt >= minWarmCols) {
                warmRows++;
            }
        }
        return warmRows >= Math.max(5, Math.round(0.014f * h));
    }

    /**
     * Проверяет, находится ли окно HERO_STATS_DIALOG в самом начале («───◊ Базовые характеристики ◊───»):
     * только на самом верху под тёмной шапкой идёт центрированный разделитель без правых чисел [0.70..0.91]
     * и без синих кнопок сворачивания «▼» (rightFrac < 0.025, тогда как на любой прокрученной странице >= 0.042).
     */
    static boolean isChartAtVeryTop(Bitmap bm) {
        int w = bm.getWidth(), h = bm.getHeight();
        int scanY0 = Math.max(0, Math.round(0.16f * h));
        int scanY1 = Math.min(h, Math.max(scanY0 + 8, Math.round(0.34f * h)));
        int sx0 = Math.max(0, Math.round(0.25f * w));
        int sw = Math.max(4, Math.min(w - sx0, Math.round(0.50f * w)));
        int[] rowBuf = new int[sw];
        int bodyTopY = Math.round(0.276f * h);
        for (int y = scanY0; y < scanY1; y++) {
            bm.getPixels(rowBuf, 0, sw, sx0, y, sw, 1);
            long lumaSum = 0L;
            for (int i = 0; i < sw; i++) {
                int c = rowBuf[i];
                lumaSum += (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
            }
            if (lumaSum / sw >= 180) {
                bodyTopY = y;
                break;
            }
        }

        int y0 = Math.min(h - 4, bodyTopY + Math.max(3, Math.round(0.005f * h)));
        int y1 = Math.min(h, bodyTopY + Math.max(14, Math.round(0.048f * h)));
        int bh = Math.max(1, y1 - y0);
        int[] fullBand = new int[w * bh];
        bm.getPixels(fullBand, 0, w, 0, y0, w, bh);

        int rx0 = Math.round(0.70f * w), rx1 = Math.max(rx0 + 2, Math.round(0.91f * w));
        int bx0 = Math.round(0.84f * w), bx1 = Math.max(bx0 + 2, Math.round(0.92f * w));
        int rightDark = 0, rightBlue = 0;
        for (int r = 0; r < bh; r++) {
            int ro = r * w;
            for (int x = rx0; x < rx1; x++) {
                int c = fullBand[ro + x];
                if ((299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000 < 140) rightDark++;
            }
            for (int x = bx0; x < bx1; x++) {
                int c = fullBand[ro + x];
                if ((c & 255) - ((c >> 16) & 255) > 45) rightBlue++;
            }
        }
        float rightFrac = rightDark / (float) (bh * (rx1 - rx0));
        float blueFrac = rightBlue / (float) (bh * (bx1 - bx0));
        return rightFrac < 0.025f && blueFrac < 0.025f;
    }

    /** Компактный отпечаток (24x16 ячеек яркости) прокручиваемой области HERO_STATS_DIALOG (и вверх, и вниз). */
    static float[] computeChartViewportFingerprint(Bitmap bm) {
        int w = bm.getWidth(), h = bm.getHeight();
        int ax0 = Math.max(0, Math.round(0.08f * w));
        int ax1 = Math.min(w, Math.max(ax0 + 16, Math.round(0.84f * w)));
        int ay0 = Math.max(0, Math.round(0.32f * h));
        int ay1 = Math.min(h, Math.max(ay0 + 24, Math.round(0.78f * h)));
        int sw = ax1 - ax0, sh = ay1 - ay0;
        int[] px = new int[sw * sh];
        bm.getPixels(px, 0, sw, ax0, ay0, sw, sh);

        final int gh = 24, gw = 16;
        float[] fp = new float[gh * gw];
        for (int gy = 0; gy < gh; gy++) {
            int ry0 = (gy * sh) / gh;
            int ry1 = Math.max(ry0 + 1, ((gy + 1) * sh) / gh);
            for (int gx = 0; gx < gw; gx++) {
                int cx0 = (gx * sw) / gw;
                int cx1 = Math.max(cx0 + 1, ((gx + 1) * sw) / gw);
                long sum = 0L;
                int cnt = 0;
                for (int r = ry0; r < ry1; r++) {
                    int ro = r * sw;
                    for (int c = cx0; c < cx1; c++) {
                        int rgb = px[ro + c];
                        sum += (299 * ((rgb >> 16) & 255) + 587 * ((rgb >> 8) & 255) + 114 * (rgb & 255)) / 1000;
                        cnt++;
                    }
                }
                fp[gy * gw + gx] = sum / (float) Math.max(1, cnt);
            }
        }
        return fp;
    }

    private static float meanAbsDiff(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length || a.length == 0) return 999f;
        float sum = 0f;
        for (int i = 0; i < a.length; i++) {
            sum += Math.abs(a[i] - b[i]);
        }
        return sum / a.length;
    }

    /** Построчное чтение видимой страницы «Характеристики героя» (HERO_STATS_DIALOG) с инверсией полярности. */
    private JSONArray readChartPageRowsInverted(Bitmap bm) {
        JSONArray out = new JSONArray();
        int w = bm.getWidth(), h = bm.getHeight();
        boolean is169 = (w / (float) h) > 0.51f;
        float vx0 = 0.078f, vx1 = 0.850f;
        float vy0 = is169 ? 0.220f : 0.278f;
        float vy1 = is169 ? 0.835f : 0.805f;
        int ax0 = Math.max(0, Math.round(vx0 * w));
        int ax1 = Math.min(w, Math.max(ax0 + 8, Math.round(vx1 * w)));
        int ay0 = Math.max(0, Math.round(vy0 * h));
        int ay1 = Math.min(h, Math.max(ay0 + 8, Math.round(vy1 * h)));
        int rw = ax1 - ax0, rh = ay1 - ay0;
        int[] px = new int[rw * rh];
        bm.getPixels(px, 0, rw, ax0, ay0, rw, rh);

        int minDark = Math.max(5, rw / 70);
        int minRowH = Math.max(10, Math.round(0.0085f * h));
        int maxRowH = Math.max(16, Math.round(0.038f * h));
        int s = -1;
        for (int r = 0; r <= rh; r++) {
            int dark = 0;
            if (r < rh) {
                int ro = r * rw;
                for (int c = 0; c < rw; c++) {
                    int rgb = px[ro + c];
                    int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                    int luma = (299 * R + 587 * G + 114 * B) / 1000;
                    if (luma < 148) dark++;
                }
            }
            boolean on = r < rh && dark >= minDark;
            if (on && s < 0) {
                s = r;
            } else if (!on && s >= 0) {
                int bh = r - s;
                if (bh >= minRowH && bh <= maxRowH) {
                    int padY = Math.max(2, Math.round(0.24f * bh));
                    float ry0 = Math.max(vy0, (ay0 + s - padY) / (float) h);
                    float ry1 = Math.min(vy1, (ay0 + r + padY) / (float) h);
                    float[] rSpan = tightChartValueSpan(bm, ry0, ry1);
                    RuTextOcrCnn.OcrLine lbl = ocrCnn.readBoxInverted(bm, vx0, ry0, 0.48f, ry1);
                    String valText = rSpan != null
                        ? ocrCnn.readBoxInverted(bm, rSpan[0], ry0, rSpan[1], ry1).rawText
                        : "";
                    if (!lbl.rawText.isEmpty() || !valText.isEmpty()) {
                        out.put(valText.isEmpty() ? lbl.rawText.trim() : (lbl.rawText + ": " + valText).trim());
                    }
                }
                s = -1;
            }
        }
        return out;
    }

    /**
     * Находит точные границы [vx0, vx1, vy0, vy1] правого числа/процента строки таблицы
     * до синей кнопки сворачивания «▼» (x >= 0.842), уточняя вертикаль по чернилам цифр.
     */
    private static float[] tightChartValueSpan(Bitmap bm, float ry0, float ry1) {
        int w = bm.getWidth(), h = bm.getHeight();
        int sy0 = Math.max(0, Math.round(ry0 * h));
        int sy1 = Math.min(h, Math.max(sy0 + 2, Math.round(ry1 * h)));
        // Кнопка «▼» начинается на x ≈ 0.845..0.855 — ищем её строго правее 0.838, не путая с голубым фоном шапки!
        int bx0 = Math.max(0, Math.round(0.838f * w));
        int bx1 = Math.min(w, Math.max(bx0 + 4, Math.round(0.935f * w)));
        int bw = bx1 - bx0, sh = sy1 - sy0;
        int[] bpx = new int[bw * sh];
        bm.getPixels(bpx, 0, bw, bx0, sy0, bw, sh);
        float maxRight = 0.922f;
        for (int cx = 0; cx < bw; cx++) {
            int blue = 0;
            for (int y = 0; y < sh; y++) {
                int c = bpx[y * bw + cx];
                int R = (c >> 16) & 255, B = c & 255;
                if (B - R > 45 && R < 115) blue++;
            }
            if (blue >= Math.max(2, sh / 4)) {
                maxRight = Math.max(0.76f, ((bx0 + cx) / (float) w) - 0.0055f);
                break;
            }
        }

        int minX = Math.max(0, Math.round(0.62f * w));
        int maxX = Math.min(w, Math.max(minX + 4, Math.round(maxRight * w)));
        int sw = maxX - minX;
        int[] px = new int[sw * sh];
        bm.getPixels(px, 0, sw, minX, sy0, sw, sh);
        int maxGap = Math.max(5, Math.round(0.022f * w));
        int lastX = -1, firstX = -1, gap = 0;
        for (int cx = sw - 1; cx >= 0; cx--) {
            int dark = 0;
            for (int y = 0; y < sh; y++) {
                int c = px[y * sw + cx];
                int luma = (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
                if (luma < 158) dark++;
            }
            if (dark >= 2) {
                if (lastX < 0) lastX = minX + cx;
                firstX = minX + cx;
                gap = 0;
            } else if (lastX >= 0 && ++gap > maxGap) {
                break;
            }
        }
        if (lastX < 0) return null;

        int relX0 = Math.max(0, firstX - minX);
        int relX1 = Math.min(sw, lastX - minX + 1);
        int topInk = -1, botInk = -1;
        for (int y = 0; y < sh; y++) {
            int dark = 0;
            for (int cx = relX0; cx < relX1; cx++) {
                int c = px[y * sw + cx];
                int luma = (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
                if (luma < 162) dark++;
            }
            if (dark >= 1) {
                if (topInk < 0) topInk = sy0 + y;
                botInk = sy0 + y;
            }
        }
        int pad = Math.max(4, Math.round(0.008f * w));
        int padY = Math.max(2, Math.round(0.003f * h));
        float outY0 = topInk >= 0 ? Math.max(sy0, topInk - padY) / (float) h : ry0;
        float outY1 = botInk >= 0 ? Math.min(sy1, botInk + 1 + padY) / (float) h : ry1;
        return new float[]{
            Math.max(0.60f, (firstX - pad) / (float) w),
            Math.min(maxRight, (lastX + pad) / (float) w),
            outY0,
            outY1
        };
    }

    private static final String[] CHART_CANONICAL_HEADERS = {
        "Общая Атака героя",
        "Общее Здоровье героя",
        "Общая Защита героя",
        "Лидерство",
        "Атака героя-воина ↑",
        "Атака героя-рейнджера ↑",
        "Атака героя-колдуна ↑",
        "Здоровье героя-воина ↑",
        "Здоровье героя-рейнджера ↑",
        "Здоровье героя-колдуна ↑",
        "Защита героя-воина ↑",
        "Защита героя-рейнджера ↑",
        "Защита героя-колдуна ↑",
        "Шанс крита ↑",
        "Урон крита ↑",
        "Скорость перезарядки навыков",
        "Урон героя-воина ↑",
        "Урон героя-рейнджера ↑",
        "Урон героя-колдуна ↑",
        "Урон монстрам ↑",
        "Урон контратаки ↑",
        "Общая Атака героя ↑",
        "Общее Здоровье героя ↑",
        "Общая Защита героя ↑",
        "Получаемый шанс крита ↓",
        "Получаемый урон крита ↓",
        "Получаемый от монстра урон ↓",
        "Сопротивление физич. урону",
        "Сопротивление энерг. урону",
        "Урон героя-воина ↓",
        "Урон героя-рейнджера ↓",
        "Урон героя-колдуна ↓",
        "Получаемый от контратаки урон ↓",
        "Получаемый героем физич. урон ↓",
        "Получаемый героем энерг. урон ↓"
    };

    private static final String[] CHART_CANONICAL_SOURCES = {
        "Бонус уровня",
        "Бонус звездного уровня",
        "Бонус снаряжения",
        "Снаряжение",
        "Бонус зданий",
        "Бонус Ворона",
        "Звездная система",
        "Бонус Зала чести",
        "Пробуждение героя",
        "Эксклюзивное оружие",
        "Бонус эксклюзивного оружия",
        "Выживший",
        "Бонус технологий",
        "VIP",
        "Оформление",
        "Навык",
        "Официальный",
        "Месячный пропуск",
        "Бонус эры"
    };

    /**
     * Структурированный разбор страницы «Характеристики героя» (HERO_STATS_DIALOG):
     * отделяет голубые шапки параметров (с кнопкой [▼] справа) от строк источников под ними,
     * обрезает левую подпись вплотную по чернилам и читает правое число/процент через readStatValueInverted.
     */
    JSONArray readChartPageStructured(Bitmap bm) {
        JSONArray out = new JSONArray();
        if (bm == null) return out;
        int w = bm.getWidth(), h = bm.getHeight();
        boolean is169 = (w / (float) h) > 0.51f;
        // Ограничиваем vx1 = 0.838f строго левее синей кнопки сворачивания «▼» (x >= 0.845f),
        // чтобы корпус «▼» (luma ~ 117) не склеивал шапку параметра с соседней строкой!
        float vx0 = 0.075f, vx1 = 0.838f;
        float vy0 = is169 ? 0.222f : 0.280f;
        float vy1 = is169 ? 0.832f : 0.802f;
        int ax0 = Math.max(0, Math.round(vx0 * w));
        int ax1 = Math.min(w, Math.max(ax0 + 8, Math.round(vx1 * w)));
        int ay0 = Math.max(0, Math.round(vy0 * h));
        int ay1 = Math.min(h, Math.max(ay0 + 8, Math.round(vy1 * h)));
        int rw = ax1 - ax0, rh = Math.max(1, ay1 - ay0);
        int[] px = new int[rw * rh];
        bm.getPixels(px, 0, rw, ax0, ay0, rw, rh);

        int minDark = Math.max(5, rw / 72);
        int rightColStart = Math.round(0.76f * rw);
        int minRowH = Math.max(5, Math.round(0.0075f * h));
        int maxRowH = Math.max(16, Math.round(0.040f * h));
        int s = -1, lastOn = -1;
        // A text band may contain one lighter pixel row (JPEG, thin glyph joints). Real 05.12 chart v1/021: «VIP 2.5%»
        // split into 11 px + 5 px bands, both below minRowH, so the row vanished and every later template label shifted.
        // The stat-popup reader already tolerates a 1 px gap; rows are ~20 px apart, so this never joins two rows.
        final int maxIntraGap = 1;
        for (int r = 0; r <= rh; r++) {
            int dark = 0, darkRight = 0;
            if (r < rh) {
                int ro = r * rw;
                for (int c = 0; c < rw; c++) {
                    int rgb = px[ro + c];
                    int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                    int luma = (299 * R + 587 * G + 114 * B) / 1000;
                    if (luma < 148) {
                        dark++;
                        if (c >= rightColStart) darkRight++;
                    }
                }
            }
            boolean on = r < rh && (dark >= minDark || darkRight >= 2);
            if (on) {
                if (s < 0) s = r;
                lastOn = r;
            } else if (s >= 0 && (r == rh || r - lastOn > maxIntraGap)) {
                int end = lastOn + 1;
                int bh = end - s;
                // Отсекаем строки, физически разрезанные верхней или нижней маской области прокрутки
                boolean clippedAtViewportEdge = (s <= 1 || end >= rh - 1);
                if (!clippedAtViewportEdge && bh >= minRowH && bh <= maxRowH) {
                    int padY = Math.max(2, Math.round(0.24f * bh));
                    float ry0 = Math.max(vy0, (ay0 + s - padY) / (float) h);
                    float ry1 = Math.min(vy1, (ay0 + end + padY) / (float) h);
                    float[] rSpan = tightChartValueSpan(bm, ry0, ry1);
                    if (rSpan != null) {
                        boolean isHdr = isChartHeaderBand(bm, ry0, ry1);
                        float[] lSpan = tightChartLabelSpan(bm, ry0, ry1, rSpan[0] - 0.015f);
                        if (lSpan != null) {
                            RuTextOcrCnn.OcrLine rawLbl = ocrCnn.readBoxInverted(bm, lSpan[0], ry0, lSpan[1], ry1);
                            RuTextOcrCnn.OcrLine valLine = ocrCnn.readStatValueInverted(bm, rSpan[0], rSpan[2], rSpan[1], rSpan[3]);
                            String valStr = valLine.rawText;
                            if (!valStr.isEmpty() && !rawLbl.rawText.trim().isEmpty()) {
                                String canon = matchCanonicalChartLabel(rawLbl.rawText, isHdr, valStr.endsWith("%"));
                                try {
                                    JSONObject item = new JSONObject();
                                    item.put("kind", isHdr ? "header" : "row");
                                    item.put("label", canon);
                                    item.put("raw_label", rawLbl.rawText.trim());
                                    item.put("value", valStr);
                                    out.put(item);
                                } catch (JSONException ignored) {
                                }
                            }
                        }
                    }
                }
                s = -1;
            }
        }
        return out;
    }

    private static boolean isChartHeaderBand(Bitmap bm, float ry0, float ry1) {
        int w = bm.getWidth(), h = bm.getHeight();
        int yMid = Math.min(h - 1, Math.max(0, Math.round(0.5f * (ry0 + ry1) * h)));
        int[] rowPx = new int[w];
        bm.getPixels(rowPx, 0, w, 0, yMid, w, 1);
        int bx0 = Math.max(0, Math.round(0.845f * w));
        int bx1 = Math.min(w, Math.round(0.928f * w));
        int blueBtn = 0;
        for (int x = bx0; x < bx1; x++) {
            int c = rowPx[x];
            int R = (c >> 16) & 255, B = c & 255;
            if (B - R > 42) blueBtn++;
        }
        int mc = rowPx[Math.min(w - 1, Math.round(0.54f * w))];
        int mR = (mc >> 16) & 255, mB = mc & 255;
        return blueBtn >= Math.max(4, Math.round(0.012f * w)) && (mB - mR) >= 20;
    }

    private static float[] tightChartLabelSpan(Bitmap bm, float ry0, float ry1, float maxRightLimit) {
        int w = bm.getWidth(), h = bm.getHeight();
        int sy0 = Math.max(0, Math.round(ry0 * h));
        int sy1 = Math.min(h, Math.max(sy0 + 2, Math.round(ry1 * h)));
        int minX = Math.max(0, Math.round(0.075f * w));
        int maxX = Math.min(w, Math.max(minX + 8, Math.round(Math.min(0.645f, maxRightLimit) * w)));
        int sw = maxX - minX, sh = sy1 - sy0;
        int[] px = new int[sw * sh];
        bm.getPixels(px, 0, sw, minX, sy0, sw, sh);
        int maxGap = Math.max(6, Math.round(0.036f * w));
        int firstX = -1, lastX = -1, gap = 0;
        for (int cx = 0; cx < sw; cx++) {
            int dark = 0;
            for (int y = 0; y < sh; y++) {
                int c = px[y * sw + cx];
                int luma = (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
                if (luma < 152) dark++;
            }
            if (dark >= 1) {
                if (firstX < 0) firstX = minX + cx;
                lastX = minX + cx;
                gap = 0;
            } else if (firstX >= 0 && ++gap > maxGap) {
                break;
            }
        }
        if (firstX < 0) return null;
        int pad = Math.max(4, Math.round(0.009f * w));
        return new float[]{
            Math.max(0.068f, (firstX - pad) / (float) w),
            Math.min(0.655f, (lastX + pad) / (float) w)
        };
    }

    private static String normalizeLabelKey(String s) {
        if (s == null) return "";
        String low = s.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if ((c >= 'а' && c <= 'я') || c == 'ё' || (c >= 'a' && c <= 'z') || c == '↑' || c == '↓') {
                sb.append(c == 'ё' ? 'е' : c);
            }
        }
        return sb.toString();
    }

    private static int editDistance(String a, String b) {
        int n = a.length(), m = b.length();
        int[] dp = new int[m + 1];
        for (int j = 0; j <= m; j++) dp[j] = j;
        for (int i = 1; i <= n; i++) {
            int prev = dp[0];
            dp[0] = i;
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int tmp = dp[j];
                int cost = (ca == b.charAt(j - 1)) ? 0 : 1;
                dp[j] = Math.min(Math.min(dp[j] + 1, dp[j - 1] + 1), prev + cost);
                prev = tmp;
            }
        }
        return dp[m];
    }

    static String matchCanonicalChartLabel(String raw, boolean isHeader, boolean isPct) {
        String key = normalizeLabelKey(raw);
        if (key.isEmpty()) return raw == null ? "" : raw.trim();
        if (!isHeader && (key.equals("vip") || key.equals("vр") || key.equals("viр") || (key.length() <= 4 && key.indexOf('v') >= 0))) {
            return "VIP";
        }
        String[] dict = isHeader ? CHART_CANONICAL_HEADERS : CHART_CANONICAL_SOURCES;
        String best = null;
        double bestScore = 999.0;
        for (int i = 0; i < dict.length; i++) {
            String cand = dict[i];
            if (isHeader) {
                boolean candFlatOnly = cand.equals("Общая Атака героя") || cand.equals("Общее Здоровье героя")
                    || cand.equals("Общая Защита героя") || cand.equals("Лидерство");
                if (isPct && candFlatOnly) continue;
                if (!isPct && !candFlatOnly) continue;
            }
            String ck = normalizeLabelKey(cand);
            int d = editDistance(key, ck);
            double score = d / (double) Math.max(3, Math.max(key.length(), ck.length()));
            if (score < bestScore) {
                bestScore = score;
                best = cand;
            }
        }
        if (best != null && (isHeader ? bestScore <= 0.62 : bestScore <= 0.50)) {
            return best;
        }
        return raw.trim();
    }

    private static String[] templateRowsForChartHeader(String hdr) {
        if (hdr == null) return null;
        if (hdr.equals("Общая Атака героя")) {
            return new String[]{
                "Бонус уровня", "Бонус звездного уровня", "Бонус снаряжения",
                "Бонус зданий", "Бонус Ворона", "Звездная система",
                "Пробуждение героя", "Эксклюзивное оружие", "Выживший"
            };
        }
        if (hdr.equals("Общее Здоровье героя")) {
            return new String[]{
                "Бонус уровня", "Бонус звездного уровня", "Бонус снаряжения",
                "Бонус зданий", "Бонус Ворона", "Звездная система",
                "Бонус Зала чести", "Пробуждение героя", "Эксклюзивное оружие"
            };
        }
        if (hdr.equals("Общая Защита героя")) {
            return new String[]{
                "Бонус уровня", "Бонус звездного уровня", "Бонус снаряжения",
                "Бонус зданий", "Бонус Ворона", "Звездная система",
                "Пробуждение героя", "Эксклюзивное оружие"
            };
        }
        if (hdr.equals("Лидерство")) {
            return new String[]{"Бонус уровня", "Бонус зданий", "Выживший", "Бонус технологий"};
        }
        if (hdr.startsWith("Атака героя-") || hdr.startsWith("Здоровье героя-") || hdr.startsWith("Защита героя-")) {
            return new String[]{
                "Снаряжение", "Бонус технологий", "VIP", "Оформление",
                "Навык", "Официальный", "Бонус Ворона", "Бонус эксклюзивного оружия"
            };
        }
        if (hdr.equals("Шанс крита ↑") || hdr.equals("Получаемый шанс крита ↓")) {
            return new String[]{"Снаряжение", "Бонус Ворона"};
        }
        if (hdr.equals("Урон крита ↑")) {
            return new String[]{"Бонус Ворона", "Бонус зданий"};
        }
        if (hdr.equals("Скорость перезарядки навыков")) {
            return new String[]{"Навык"};
        }
        if (hdr.startsWith("Урон героя-") && hdr.endsWith("↑")) {
            return new String[]{
                "Бонус технологий", "Бонус Ворона", "Бонус зданий",
                "Оформление", "Бонус эксклюзивного оружия", "Бонус эры"
            };
        }
        if (hdr.equals("Урон монстрам ↑")) {
            return new String[]{"Бонус зданий", "Оформление"};
        }
        if (hdr.equals("Урон контратаки ↑") || hdr.equals("Получаемый урон крита ↓") || hdr.equals("Получаемый от контратаки урон ↓")) {
            return new String[]{"Снаряжение"};
        }
        if (hdr.equals("Общая Атака героя ↑") || hdr.equals("Общее Здоровье героя ↑") || hdr.equals("Общая Защита героя ↑")) {
            return new String[]{"Звездная система"};
        }
        if (hdr.equals("Получаемый от монстра урон ↓")) {
            return new String[]{"Месячный пропуск"};
        }
        if (hdr.equals("Сопротивление физич. урону") || hdr.equals("Сопротивление энерг. урону")) {
            return new String[]{"Снаряжение", "Пробуждение героя"};
        }
        if (hdr.startsWith("Урон героя-") && hdr.endsWith("↓")) {
            return new String[]{"Бонус зданий", "Бонус технологий"};
        }
        if (hdr.equals("Получаемый героем физич. урон ↓") || hdr.equals("Получаемый героем энерг. урон ↓")) {
            return new String[]{"Бонус технологий", "Бонус эксклюзивного оружия"};
        }
        return null;
    }

    static boolean isCompleteCachedChartSections(JSONArray secs) {
        if (secs == null || secs.length() == 0) return false;
        java.util.HashSet<String> seenTitles = new java.util.HashSet<String>();
        for (int i = 0; i < secs.length(); i++) {
            JSONObject s = secs.optJSONObject(i);
            if (s == null) return false;
            String t = s.optString("title", "").trim();
            if (t.isEmpty() || !seenTitles.add(t)) return false;
        }
        return !seenTitles.isEmpty();
    }

    static void healCachedHealthPopupLabels(JSONObject statPopups) {
        if (statPopups == null) return;
        JSONObject hp = statPopups.optJSONObject("health");
        if (hp == null) return;
        JSONArray rows = hp.optJSONArray("rows");
        if (rows == null || rows.length() != 10) return;
        String[] canon = canonicalPopupLabels("health", 10);
        JSONArray lines = new JSONArray();
        for (int i = 0; i < 10; i++) {
            JSONObject r = rows.optJSONObject(i);
            if (r == null) continue;
            long v = r.optLong("value", 0L);
            try {
                r.put("label", canon[i]);
                lines.put(canon[i] + ": " + v);
            } catch (JSONException ignored) {
            }
        }
        try {
            hp.put("lines", lines);
        } catch (JSONException ignored) {
        }
    }

    private static String normalizeChartPctValue(String val, boolean expectPct) {
        if (val == null || val.isEmpty()) return "";
        if (!expectPct) return val;
        if (val.endsWith("%")) {
            String num = val.substring(0, val.length() - 1);
            if (num.indexOf('.') < 0 && num.length() >= 2) {
                return num.substring(0, num.length() - 1) + "." + num.substring(num.length() - 1) + "%";
            }
            return val;
        }
        StringBuilder dg = new StringBuilder();
        for (int i = 0; i < val.length(); i++) {
            char ch = val.charAt(i);
            if (ch >= '0' && ch <= '9') dg.append(ch);
        }
        if (dg.length() == 0) return val;
        if (dg.length() == 1) return dg.toString() + ".0%";
        return dg.substring(0, dg.length() - 1) + "." + dg.substring(dg.length() - 1) + "%";
    }

    /** Собирает и дедуплицирует секции параметров HERO_STATS_DIALOG по всем пролистанным страницам. */
    static JSONArray mergeChartSectionPages(JSONArray pages, boolean scrolledTopToBottom) {
        return mergeChartSectionPagesForClass(pages, scrolledTopToBottom, "воина");
    }

    private static String[] orderedChartHeaders(String classGenitive) {
        String cg = (classGenitive == null || classGenitive.isEmpty()) ? "воина" : classGenitive;
        return new String[]{
            "Общая Атака героя",
            "Общее Здоровье героя",
            "Общая Защита героя",
            "Лидерство",
            "Атака героя-" + cg + " ↑",
            "Шанс крита ↑",
            "Урон крита ↑",
            "Скорость перезарядки навыков",
            "Урон героя-" + cg + " ↑",
            "Урон монстрам ↑",
            "Урон контратаки ↑",
            "Общая Атака героя ↑",
            "Здоровье героя-" + cg + " ↑",
            "Защита героя-" + cg + " ↑",
            "Получаемый шанс крита ↓",
            "Получаемый урон крита ↓",
            "Получаемый от монстра урон ↓",
            "Сопротивление физич. урону",
            "Сопротивление энерг. урону",
            "Урон героя-" + cg + " ↓",
            "Получаемый от контратаки урон ↓",
            "Общее Здоровье героя ↑",
            "Общая Защита героя ↑",
            "Получаемый героем физич. урон ↓",
            "Получаемый героем энерг. урон ↓"
        };
    }

    static String heroClassGenitiveRu(String nameRu) {
        if (nameRu == null) return "воина";
        String n = nameRu.trim();
        if ("Синтия".equals(n) || "Красная Леди".equals(n) || "Шэдоу".equals(n)
                || "Гриффит".equals(n) || "Эш".equals(n) || "Бестар".equals(n)
                || "Робин".equals(n) || "Луи".equals(n) || "Белл".equals(n)) {
            return "рейнджера";
        }
        if ("Анни".equals(n) || "Джокер".equals(n) || "Ульфрид".equals(n)
                || "Хастар".equals(n) || "Стеллар".equals(n) || "Гренвальд".equals(n)
                || "Кафа".equals(n) || "Билли".equals(n) || "Николь".equals(n)) {
            return "колдуна";
        }
        return "воина";
    }

    private static String detectClassGenitiveFromPages(JSONArray pages, String fallbackClassGenitive) {
        boolean hasExplicitClass = fallbackClassGenitive != null && !fallbackClassGenitive.trim().isEmpty();
        String fb = hasExplicitClass ? fallbackClassGenitive.trim() : "воина";
        if (pages == null) return fb;
        int wVote = 0, rVote = 0, mVote = 0;
        for (int pi = 0; pi < pages.length(); pi++) {
            JSONArray page = pages.optJSONArray(pi);
            if (page == null) continue;
            for (int ri = 0; ri < page.length(); ri++) {
                JSONObject item = page.optJSONObject(ri);
                if (item == null || !"header".equals(item.optString("kind", ""))) continue;
                String k = normalizeLabelKey(item.optString("raw_label", ""));
                if (k.contains("рейндж")) rVote++;
                else if (k.contains("колдун")) mVote++;
                else if (k.contains("воин")) wVote++;
            }
        }
        int minVotes = hasExplicitClass ? 2 : 1;
        if (rVote >= minVotes && rVote > wVote && rVote > mVote) return "рейнджера";
        if (mVote >= minVotes && mVote > wVote && mVote > rVote) return "колдуна";
        if (wVote >= minVotes && wVote > rVote && wVote > mVote) return "воина";
        return fb;
    }

    private static double scoreHeaderAgainstCanonical(String rawLbl, String val, String cand, int si, boolean afterBasic) {
        boolean candFlat = (si < 4);
        if (afterBasic && candFlat) return 999.0;
        if (val.endsWith("%") && candFlat) return 999.0;
        String kRaw = normalizeLabelKey(rawLbl);
        String ck = normalizeLabelKey(cand);
        if (kRaw.isEmpty() || ck.isEmpty()) return 999.0;
        int d = editDistance(kRaw, ck);
        double sc = d / (double) Math.max(4, Math.max(kRaw.length(), ck.length()));
        boolean rawUp = rawLbl.indexOf('↑') >= 0;
        boolean rawDn = rawLbl.indexOf('↓') >= 0;
        boolean candUp = cand.indexOf('↑') >= 0;
        boolean candDn = cand.indexOf('↓') >= 0;
        if ((rawUp && candDn) || (rawDn && candUp)) sc += 0.45;
        else if ((rawUp && candUp) || (rawDn && candDn)) sc -= 0.06;
        return sc;
    }

    static JSONArray mergeChartSectionPagesForClass(JSONArray pages, boolean scrolledTopToBottom, String classGenitive) {
        JSONArray out = new JSONArray();
        if (pages == null || pages.length() == 0) return out;
        String resolvedClass = detectClassGenitiveFromPages(pages, classGenitive);
        String[] seq = orderedChartHeaders(resolvedClass);
        JSONObject[] byCanonIdx = new JSONObject[seq.length];
        int n = pages.length();
        int minAllowedIdx = 0;

        for (int pi = 0; pi < n; pi++) {
            int idx = scrolledTopToBottom ? pi : (n - 1 - pi);
            JSONArray page = pages.optJSONArray(idx);
            if (page == null) continue;

            int pageMinIdx = Math.max(0, minAllowedIdx - 7);
            boolean afterBasic = (minAllowedIdx >= 4 && pageMinIdx >= 4);
            int winStart = pageMinIdx;
            int winEnd = Math.min(seq.length - 1, Math.max(pageMinIdx + 12, minAllowedIdx + 12));

            // 1) Монотонное выравнивание всех шапок страницы к канонической последовательности seq[winStart..winEnd]
            java.util.List<Integer> hdrRows = new java.util.ArrayList<Integer>();
            for (int ri = 0; ri < page.length(); ri++) {
                JSONObject it = page.optJSONObject(ri);
                if (it == null || !"header".equals(it.optString("kind", ""))) continue;
                String rl = it.optString("raw_label", it.optString("label", "")).trim();
                String vl = it.optString("value", "").trim();
                if (!rl.isEmpty() && !vl.isEmpty()) hdrRows.add(Integer.valueOf(ri));
            }

            int H = hdrRows.size();
            int[] assignedHeaderSeqIdx = new int[page.length()];
            java.util.Arrays.fill(assignedHeaderSeqIdx, -1);
            if (H > 0 && winStart <= winEnd) {
                int S = seq.length;
                // state s in [0..S]: s < S означает последняя сопоставленная шапка = s; s == S означает ещё ни одна не сопоставлена
                double[][] dp = new double[H + 1][S + 1];
                int[][] backState = new int[H + 1][S + 1];
                int[][] backPick = new int[H + 1][S + 1];
                for (int h = 0; h <= H; h++) {
                    java.util.Arrays.fill(dp[h], 1e9);
                    java.util.Arrays.fill(backState[h], -1);
                    java.util.Arrays.fill(backPick[h], -1);
                }
                dp[0][S] = 0.0;
                for (int h = 0; h < H; h++) {
                    JSONObject it = page.optJSONObject(hdrRows.get(h).intValue());
                    String rl = it.optString("raw_label", it.optString("label", "")).trim();
                    String vl = it.optString("value", "").trim();
                    for (int prev = 0; prev <= S; prev++) {
                        double curCost = dp[h][prev];
                        if (curCost >= 1e8) continue;
                        // Вариант А: пропустить шумную ложную шапку
                        double skipCost = curCost + 0.78;
                        if (skipCost < dp[h + 1][prev]) {
                            dp[h + 1][prev] = skipCost;
                            backState[h + 1][prev] = prev;
                            backPick[h + 1][prev] = -1;
                        }
                        // Вариант Б: сопоставить шапку с seq[si]
                        int sFrom = (prev == S) ? winStart : (prev + 1);
                        int sTo = (prev == S) ? winEnd : Math.min(winEnd, prev + 3);
                        for (int si = sFrom; si <= sTo; si++) {
                            double mCost = scoreHeaderAgainstCanonical(rl, vl, seq[si], si, afterBasic);
                            if (mCost > 0.86) continue;
                            double stepPen = 0.0;
                            if (prev == S) {
                                if (si >= pageMinIdx && si <= minAllowedIdx + 2) stepPen = -0.05;
                            } else {
                                int dSi = si - prev;
                                stepPen = (dSi == 1) ? -0.04 : (dSi == 2 ? 0.22 : 0.48);
                            }
                            double nextCost = curCost + mCost + stepPen;
                            if (nextCost < dp[h + 1][si]) {
                                dp[h + 1][si] = nextCost;
                                backState[h + 1][si] = prev;
                                backPick[h + 1][si] = si;
                            }
                        }
                    }
                }
                int bestEndState = S;
                double bestEndCost = dp[H][S];
                for (int s = 0; s < S; s++) {
                    if (dp[H][s] < bestEndCost) {
                        bestEndCost = dp[H][s];
                        bestEndState = s;
                    }
                }
                int curSt = bestEndState;
                for (int h = H; h >= 1; h--) {
                    int pick = backPick[h][curSt];
                    if (pick >= 0) {
                        assignedHeaderSeqIdx[hdrRows.get(h - 1).intValue()] = pick;
                    }
                    curSt = backState[h][curSt];
                    if (curSt < 0) break;
                }
            }

            // 2а) Приклеиваем верхние строки страницы (до первой голубой шапки) к предыдущей секции seq[firstSeqIdx - 1]
            int firstHdrRi = -1;
            int firstSeqIdx = -1;
            for (int ri = 0; ri < page.length(); ri++) {
                if (assignedHeaderSeqIdx[ri] >= 0) {
                    firstHdrRi = ri;
                    firstSeqIdx = assignedHeaderSeqIdx[ri];
                    break;
                }
            }
            if (firstHdrRi > 0 && firstSeqIdx > 0) {
                java.util.List<JSONObject> leadRows = new java.util.ArrayList<JSONObject>();
                for (int ri = 0; ri < firstHdrRi; ri++) {
                    JSONObject it = page.optJSONObject(ri);
                    if (it == null || !"row".equals(it.optString("kind", ""))) continue;
                    String rl = it.optString("raw_label", it.optString("label", "")).trim();
                    String vl = it.optString("value", "").trim();
                    if (!rl.isEmpty() && !vl.isEmpty()) leadRows.add(it);
                }
                int prevIdx = firstSeqIdx - 1;
                String prevTitle = seq[prevIdx];
                String[] prevTpl = templateRowsForChartHeader(prevTitle);
                boolean prevPct = (prevIdx >= 4);
                if (prevTpl != null && !leadRows.isEmpty()) {
                    int L = prevTpl.length;
                    JSONObject prevSec = byCanonIdx[prevIdx];
                    if (prevSec != null) {
                        JSONArray pRows = prevSec.optJSONArray("rows");
                        int M = pRows != null ? pRows.length() : 0;
                        int K = Math.min(leadRows.size(), L);
                        if (pRows != null && M < L && M + K >= L) {
                            int startLead = leadRows.size() - K;
                            // 1) Проверяем перекрытие уже прочитанных верхних строк с началом leadRows
                            int overlapCount = 0, overlapMatch = 0;
                            for (int pos = L - K; pos < M; pos++) {
                                overlapCount++;
                                String existV = pRows.optJSONObject(pos).optString("value", "").trim();
                                String candV = normalizeChartPctValue(
                                    leadRows.get(startLead + (pos - (L - K))).optString("value", "").trim(), prevPct);
                                if (existV.equals(candV)) overlapMatch++;
                            }
                            boolean acceptTail = (overlapCount > 0 && overlapMatch * 2 >= overlapCount);
                            // 2) Если перекрытия строк нет (стык ровно между строкой M-1 и M), проверяем сходимость суммы с шапкой!
                            if (!acceptTail && !prevPct) {
                                try {
                                    long hdrV = Long.parseLong(prevSec.optString("raw_total", prevSec.optString("total", "")).trim());
                                    long sumAll = 0L;
                                    for (int pos = 0; pos < M; pos++) {
                                        sumAll += Long.parseLong(pRows.optJSONObject(pos).optString("value", "0").trim());
                                    }
                                    for (int pos = M; pos < L; pos++) {
                                        String cv = leadRows.get(startLead + (pos - (L - K))).optString("value", "").trim();
                                        sumAll += Long.parseLong(cv);
                                    }
                                    if (hdrV > 0L && Math.abs(hdrV - sumAll) <= ABS_STAT_TOLERANCE) acceptTail = true;
                                } catch (Exception ignored) {
                                }
                            } else if (!acceptTail && prevPct) {
                                long hdr10 = parseTenthsPct(prevSec.optString("raw_total", prevSec.optString("total", "")));
                                long sum10 = 0L;
                                boolean ok10 = hdr10 >= 0L;
                                for (int pos = 0; pos < M && ok10; pos++) {
                                    long v10 = parseTenthsPct(pRows.optJSONObject(pos).optString("value", ""));
                                    if (v10 < 0L) ok10 = false; else sum10 += v10;
                                }
                                for (int pos = M; pos < L && ok10; pos++) {
                                    String cv = normalizeChartPctValue(
                                        leadRows.get(startLead + (pos - (L - K))).optString("value", "").trim(), true);
                                    long v10 = parseTenthsPct(cv);
                                    if (v10 < 0L) ok10 = false; else sum10 += v10;
                                }
                                if (ok10 && Math.abs(hdr10 - sum10) <= 2L) acceptTail = true;
                            }
                            if (acceptTail) {
                                for (int pos = M; pos < L; pos++) {
                                    String rawVal = leadRows.get(startLead + (pos - (L - K))).optString("value", "").trim();
                                    String cleanVal = normalizeChartPctValue(rawVal, prevPct);
                                    try {
                                        JSONObject rj = new JSONObject();
                                        rj.put("label", prevTpl[pos]);
                                        rj.put("value", cleanVal);
                                        rj.put("raw_value", rawVal);
                                        pRows.put(rj);
                                    } catch (JSONException ignored) {
                                    }
                                }
                            }
                        }
                    } else if (leadRows.size() == L) {
                        // Шапка prevIdx оказалась срезана верхней кромкой, но все L её строк целиком видны перед firstSeqIdx
                        boolean typesMatch = true;
                        for (int j = 0; j < L; j++) {
                            String rv = leadRows.get(j).optString("value", "").trim();
                            if (!prevPct && rv.endsWith("%")) { typesMatch = false; break; }
                        }
                        if (typesMatch) {
                            try {
                                prevSec = new JSONObject();
                                prevSec.put("title", prevTitle);
                                prevSec.put("total", "");
                                prevSec.put("raw_total", "");
                                prevSec.put("is_percent", prevPct);
                                JSONArray pRows = new JSONArray();
                                for (int j = 0; j < L; j++) {
                                    JSONObject rj = new JSONObject();
                                    rj.put("label", prevTpl[j]);
                                    rj.put("value", normalizeChartPctValue(leadRows.get(j).optString("value", "").trim(), prevPct));
                                    rj.put("raw_value", leadRows.get(j).optString("value", "").trim());
                                    pRows.put(rj);
                                }
                                prevSec.put("rows", pRows);
                                byCanonIdx[prevIdx] = prevSec;
                            } catch (JSONException ignored) {
                            }
                        }
                    }
                }
            }

            // 2) Собираем секции и их строки источников
            JSONObject curSec = null;
            int curSecRowCursor = -1;
            for (int ri = 0; ri < page.length(); ri++) {
                JSONObject item = page.optJSONObject(ri);
                if (item == null) continue;
                String kind = item.optString("kind", "");
                String rawLbl = item.optString("raw_label", item.optString("label", "")).trim();
                String val = item.optString("value", "").trim();
                if (rawLbl.isEmpty() || val.isEmpty()) continue;

                if ("header".equals(kind)) {
                    int bestIdx = assignedHeaderSeqIdx[ri];
                    if (bestIdx < 0) {
                        curSec = null;
                        curSecRowCursor = -1;
                        continue;
                    }
                    String canonTitle = seq[bestIdx];
                    minAllowedIdx = Math.max(minAllowedIdx, bestIdx);
                    boolean isPctHdr = (bestIdx >= 4) || val.endsWith("%");
                    String cleanTotal = normalizeChartPctValue(val, isPctHdr);

                    JSONObject existing = byCanonIdx[bestIdx];
                    if (existing != null) {
                        curSec = existing;
                        if (existing.optString("raw_total", "").isEmpty() && !cleanTotal.isEmpty()) {
                            try {
                                existing.put("raw_total", cleanTotal);
                                existing.put("total", cleanTotal);
                                existing.put("raw_ocr_total", val);
                            } catch (JSONException ignored) {
                            }
                        } else if (isPctHdr && val.endsWith("%") && !existing.optString("total", "").endsWith("%")) {
                            try {
                                existing.put("raw_total", cleanTotal);
                                existing.put("total", cleanTotal);
                                existing.put("raw_ocr_total", val);
                            } catch (JSONException ignored) {
                            }
                        }
                    } else {
                        try {
                            curSec = new JSONObject();
                            curSec.put("title", canonTitle);
                            curSec.put("total", cleanTotal);
                            curSec.put("raw_total", cleanTotal);
                            curSec.put("raw_ocr_total", val);
                            curSec.put("is_percent", isPctHdr);
                            curSec.put("rows", new JSONArray());
                            byCanonIdx[bestIdx] = curSec;
                        } catch (JSONException ignored) {
                            curSec = null;
                        }
                    }
                    curSecRowCursor = 0;
                } else if (curSec != null && curSecRowCursor >= 0) {
                    boolean secPct = curSec.optBoolean("is_percent", false);
                    String[] tpl = templateRowsForChartHeader(curSec.optString("title", ""));
                    JSONArray rows = curSec.optJSONArray("rows");
                    int pos = curSecRowCursor++;
                    if (rows != null && (tpl == null || pos < tpl.length)) {
                        String cleanLabel = (tpl != null) ? tpl[pos] : matchCanonicalChartLabel(rawLbl, false, secPct);
                        String cleanVal = normalizeChartPctValue(val, secPct);
                        JSONObject dupObj = null;
                        for (int k = 0; k < rows.length(); k++) {
                            JSONObject ex = rows.optJSONObject(k);
                            if (ex != null && cleanLabel.equals(ex.optString("label", ""))) {
                                dupObj = ex;
                                break;
                            }
                        }
                        if (dupObj == null) {
                            try {
                                JSONObject rj = new JSONObject();
                                rj.put("label", cleanLabel);
                                rj.put("value", cleanVal);
                                rj.put("raw_value", val);
                                rows.put(rj);
                            } catch (JSONException ignored) {
                            }
                        } else if (secPct && val.endsWith("%")) {
                            try {
                                dupObj.put("value", cleanVal);
                                dupObj.put("raw_value", val);
                            } catch (JSONException ignored) {
                            }
                        }
                    }
                }
            }
        }

        // 3) Канонический порядок 0..24 + перекрёстная сверка шапки с полной суммой строк источников
        for (int si = 0; si < seq.length; si++) {
            JSONObject sec = byCanonIdx[si];
            if (sec == null) continue;
            String[] tpl = templateRowsForChartHeader(sec.optString("title", ""));
            JSONArray rows = sec.optJSONArray("rows");
            if (sec.optBoolean("is_percent", false)) {
                // Row labels come from the template by POSITION, not from the OCR'd label. A missed row
                // therefore shifts every later label (real 05.12 chart: «VIP 2.5%» lost → «Навык 20%» shown
                // as «Оформление»). And the header was formerly replaced by the row sum when they differed,
                // so a misread row overwrote a correct header (real: «Общая Защита героя ↑» 5.0% → 50.6%).
                // A percent section is kept with rows only if every template row is present, each value has
                // exactly one decimal, and the rows add up exactly to the header as read. Otherwise the rows
                // are dropped and the section is marked unverified; the header is never computed.
                // The text CNN also reads '%' as '6' («5.0%» → «506» → 50.6%). Such a value gets a second
                // candidate; the section is accepted only if exactly ONE combination of candidates adds up.
                // (A one-row section whose header and row are both «506» is therefore ambiguous, not 50.6%.)
                boolean verified = false;
                if (tpl != null && rows != null && rows.length() == tpl.length) {
                    long[][] cand = new long[rows.length() + 1][];
                    cand[0] = pctCandidates10(sec.optString("total", ""), sec.optString("raw_ocr_total", null));
                    for (int k = 0; k < rows.length(); k++) {
                        JSONObject rk = rows.optJSONObject(k);
                        cand[k + 1] = rk == null ? new long[0]
                            : pctCandidates10(rk.optString("value", ""), rk.optString("raw_value", null));
                    }
                    long[] pick = uniqueExactPctCombination(cand);
                    if (pick != null) {
                        verified = true;
                        try {
                            sec.put("total", formatTenthsPct(pick[0]));
                            for (int k = 0; k < rows.length(); k++) rows.getJSONObject(k).put("value", formatTenthsPct(pick[k + 1]));
                        } catch (JSONException e) {
                            verified = false;
                        }
                    }
                }
                try {
                    sec.put("verified", verified);
                    if (!verified) {
                        // Diagnostic only (UI and sums read "rows"): keep what was read and why it was
                        // refused, so a device-only refusal (11.12: last section of EVERY hero) can be
                        // diagnosed from the upload instead of guessed.
                        String why = tpl == null ? "no_template"
                            : rows == null ? "no_rows"
                            : rows.length() != tpl.length ? ("row_count_" + rows.length() + "_of_" + tpl.length)
                            : "no_unique_exact_sum";
                        sec.put("rejected_reason", why);
                        sec.put("rejected_raw_total", sec.optString("raw_ocr_total", ""));
                        if (rows != null) sec.put("rejected_rows", new JSONArray(rows.toString()));
                        sec.put("rows", new JSONArray());
                    }
                } catch (JSONException ignored) {
                }
            } else if (tpl != null && rows != null && rows.length() == tpl.length) {
                long sumInt = 0L;
                boolean allOk = true;
                for (int k = 0; k < rows.length(); k++) {
                    JSONObject rk = rows.optJSONObject(k);
                    try {
                        long v = Long.parseLong(rk != null ? rk.optString("value", "").trim() : "");
                        if (v < 0L) { allOk = false; break; }
                        sumInt += v;
                    } catch (Exception e) {
                        allOk = false;
                        break;
                    }
                }
                long hdrInt = -1L;
                try {
                    hdrInt = Long.parseLong(sec.optString("total", "").trim());
                } catch (Exception ignored) {
                }
                if (allOk && sumInt >= 0L && hdrInt < 0L) {
                    try {
                        sec.put("total", Long.toString(sumInt));
                    } catch (JSONException ignored) {
                    }
                }
            }
            sec.remove("raw_ocr_total");
            JSONArray outRows = sec.optJSONArray("rows");
            if (outRows != null) for (int k = 0; k < outRows.length(); k++) {
                JSONObject rk = outRows.optJSONObject(k);
                if (rk != null) rk.remove("raw_value");
            }
            out.put(sec);
        }
        return out;
    }

    /**
     * Percent candidates in tenths. A value read with an explicit '%' in the strict form is trusted as is.
     * Otherwise a final '6' may be the '%' sign: «506» / «5.06» → 50.6% or 5.0%.
     */
    static long[] pctCandidates10(String normalized, String raw) {
        long main = strictTenthsPct(normalized);
        String r = raw == null ? "" : raw.trim();
        if (r.indexOf('%') >= 0 && strictTenthsPct(r) >= 0L) return new long[]{strictTenthsPct(r)};
        StringBuilder dg = new StringBuilder();
        for (int i = 0; i < r.length(); i++) if (r.charAt(i) >= '0' && r.charAt(i) <= '9') dg.append(r.charAt(i));
        long alt = -1L;
        if (dg.length() >= 3 && dg.charAt(dg.length() - 1) == '6') {
            alt = strictTenthsPct(normalizeChartPctValue(dg.substring(0, dg.length() - 1) + "%", true));
        }
        if (main >= 0L && alt >= 0L && alt != main) return new long[]{main, alt};
        if (main >= 0L) return new long[]{main};
        if (alt >= 0L) return new long[]{alt};
        return new long[0];
    }

    /** cand[0] = header, cand[1..] = rows. Returns the only combination with rows summing exactly to the header. */
    static long[] uniqueExactPctCombination(long[][] cand) {
        int combos = 1;
        for (long[] c : cand) {
            if (c == null || c.length == 0) return null;
            combos *= c.length;
            if (combos > 64) return null;
        }
        long[] found = null;
        int[] idx = new int[cand.length];
        for (int n = 0; n < combos; n++) {
            int rem = n;
            for (int i = 0; i < cand.length; i++) { idx[i] = rem % cand[i].length; rem /= cand[i].length; }
            long sum = 0L;
            for (int i = 1; i < cand.length; i++) sum += cand[i][idx[i]];
            if (sum != cand[0][idx[0]]) continue;
            if (found != null) return null;
            found = new long[cand.length];
            for (int i = 0; i < cand.length; i++) found[i] = cand[i][idx[i]];
        }
        return found;
    }

    static String formatTenthsPct(long v10) {
        return (v10 / 10L) + "." + (v10 % 10L) + "%";
    }

    private boolean allStatPopupsDone() {
        for (int i = 0; i < 4; i++) {
            if (!statPopupDone[i]) return false;
        }
        return true;
    }

    private static JSONArray cleanChartSectionsForOutput(JSONArray merged) {
        if (merged == null) return new JSONArray();
        JSONArray out = new JSONArray();
        for (int i = 0; i < merged.length(); i++) {
            JSONObject s = merged.optJSONObject(i);
            if (s == null) continue;
            try {
                JSONObject copy = new JSONObject(s.toString());
                copy.remove("raw_total");
                out.put(copy);
            } catch (JSONException ignored) {
                out.put(s);
            }
        }
        return out;
    }

    /**
     * Заполняет curHeroObs.stat_popups напрямую из первых 4 канонических секций диаграммы
     * («Общая Атака героя», «Общее Здоровье героя», «Общая Защита героя», «Лидерство»),
     * если в секции присутствуют все шаблонные строки и их сумма совпадает (<= 3) с шапкой секции
     * или с итоговым числом на карточке героя. Возвращает текст ошибки десинхрона сети или null.
     */
    private String populateVerifiedStatPopupsFromChart(JSONArray mergedChart, String seen) {
        if (mergedChart == null || curHeroObs == null) return null;
        final String[] titles = {
            "Общая Атака героя",
            "Общее Здоровье героя",
            "Общая Защита героя",
            "Лидерство"
        };
        for (int k = 0; k < 4; k++) {
            if (statPopupDone[k]) continue;
            String title = titles[k];
            String statKey = STAT_KEYS[k];
            String[] expectedRows = templateRowsForChartHeader(title);
            if (expectedRows == null) continue;

            JSONObject sec = null;
            for (int i = 0; i < mergedChart.length(); i++) {
                JSONObject cand = mergedChart.optJSONObject(i);
                if (cand != null && title.equals(cand.optString("title", ""))) {
                    sec = cand;
                    break;
                }
            }
            if (sec == null) continue;
            JSONArray rows = sec.optJSONArray("rows");
            if (rows == null || rows.length() != expectedRows.length) continue;

            // Восстанавливаем канонический порядок строк секции (на случай склейки хвоста со следующей страницы)
            long[] vals = new long[expectedRows.length];
            boolean allFound = true;
            long bonusSum = 0L;
            for (int ri = 0; ri < expectedRows.length; ri++) {
                String wantLbl = expectedRows[ri];
                long foundVal = -1L;
                for (int j = 0; j < rows.length(); j++) {
                    JSONObject rj = rows.optJSONObject(j);
                    if (rj != null && wantLbl.equals(rj.optString("label", ""))) {
                        try {
                            foundVal = Long.parseLong(rj.optString("value", "").trim());
                        } catch (Exception ignored) {
                            foundVal = -1L;
                        }
                        break;
                    }
                }
                if (foundVal < 0L) {
                    allFound = false;
                    break;
                }
                vals[ri] = foundVal;
                bonusSum += foundVal;
            }
            if (!allFound || bonusSum <= 0L) continue;

            long rawHdrTotal = -1L;
            try {
                String rt = sec.optString("raw_total", "").trim();
                if (!rt.isEmpty()) rawHdrTotal = Long.parseLong(rt);
            } catch (Exception ignored) {
            }
            long cardTotal = -1L;
            try {
                String ct = curHeroObs.optString(statKey, "").replaceAll("[^0-9]", "");
                if (!ct.isEmpty()) cardTotal = Long.parseLong(ct);
            } catch (Exception ignored) {
            }

            final long tol = ABS_STAT_TOLERANCE;
            long verifiedTotal = -1L;
            if (rawHdrTotal > 0L && Math.abs(bonusSum - rawHdrTotal) <= tol) {
                verifiedTotal = rawHdrTotal;
            } else if (rawHdrTotal <= 0L && cardTotal > 0L && Math.abs(bonusSum - cardTotal) <= tol) {
                verifiedTotal = cardTotal;
            }
            if (verifiedTotal <= 0L) {
                recordStatSumCheck(statKey, rawHdrTotal > 0L ? rawHdrTotal : cardTotal, bonusSum, "chart_dialog");
                continue;
            }

            recordStatSumCheck(statKey, verifiedTotal, bonusSum, "chart_dialog");
            if (!statTotalMatchesCard(cardStatTotals[k], verifiedTotal)) {
                // The chart header passed the ±4 sum check but disagrees with the card:
                // leave the section open so the stat window must confirm the card value.
                continue;
            }
            try {
                JSONArray popupItems = new JSONArray();
                JSONArray popupLines = new JSONArray();
                JSONObject r0 = new JSONObject();
                r0.put("label", title);
                r0.put("value", verifiedTotal);
                r0.put("conf", 1.0);
                popupItems.put(r0);
                popupLines.put(title + ": " + verifiedTotal);
                JSONArray orderedChartRows = new JSONArray();
                for (int ri = 0; ri < expectedRows.length; ri++) {
                    JSONObject rk = new JSONObject();
                    rk.put("label", expectedRows[ri]);
                    rk.put("value", vals[ri]);
                    rk.put("conf", 1.0);
                    popupItems.put(rk);
                    popupLines.put(expectedRows[ri] + ": " + vals[ri]);

                    JSONObject cr = new JSONObject();
                    cr.put("label", expectedRows[ri]);
                    cr.put("value", Long.toString(vals[ri]));
                    orderedChartRows.put(cr);
                }
                sec.put("rows", orderedChartRows);
                sec.put("total", Long.toString(verifiedTotal));

                JSONObject popupData = new JSONObject();
                popupData.put("total", verifiedTotal);
                popupData.put("bonus_sum", bonusSum);
                popupData.put("min_conf", 1.0);
                popupData.put("source", "chart_dialog");
                popupData.put("rows", popupItems);
                popupData.put("lines", popupLines);

                if (isClientGlobalBonusDesynced(popupData, statKey, curHeroBm)) {
                    return "Сбой клиента игры после обрыва сети: глобальные бонусы аккаунта (Здания/Ворон) = 0 при БМ "
                        + (curHeroBm == null ? "?" : curHeroBm) + " — перезапустите игру перед обходом, стоп без записи";
                }

                curHeroObs.getJSONObject("stat_popups").put(statKey, popupData);
                curHeroObs.put(statKey, Long.toString(verifiedTotal));
                statPopupDone[k] = true;
            } catch (JSONException ignored) {
            }
        }
        return null;
    }

    private JSONObject currentStatSumCheck(String key) {
        JSONObject checks = curHeroObs != null ? curHeroObs.optJSONObject("stat_sum_checks") : null;
        return checks != null ? checks.optJSONObject(key) : null;
    }

    static String describeStatSumFailure(JSONObject check, String label) {
        if (check == null || !"stat_popup".equals(check.optString("source"))
                || !check.has("total") || !check.has("bonus_sum") || !check.has("difference")) return null;
        long total = check.optLong("total", -1L), sum = check.optLong("bonus_sum", -1L);
        long difference = total - sum;
        if (total <= 0L || sum < 0L || check.optLong("difference") != difference
                || Math.abs(difference) <= ABS_STAT_TOLERANCE) return null;
        return "Не сошлась сумма «" + label + "»: прочитанный итог " + total
            + ", сумма бонусов " + sum + ", разница " + (difference > 0L ? "+" : "") + difference
            + ", допустимо ±" + ABS_STAT_TOLERANCE + " — стоп без записи";
    }

    private void recordStatSumCheck(String key, long total, long sum, String source) {
        if (curHeroObs == null || total <= 0L || sum < 0L) return;
        try {
            JSONObject checks = curHeroObs.optJSONObject("stat_sum_checks");
            if (checks == null) { checks = new JSONObject(); curHeroObs.put("stat_sum_checks", checks); }
            JSONObject previous = checks.optJSONObject(key);
            checks.put(key, new JSONObject().put("total", total).put("bonus_sum", sum)
                .put("difference", total - sum).put("tolerance", ABS_STAT_TOLERANCE)
                .put("original_total", previous != null ? previous.optLong("original_total", total) : total)
                .put("original_bonus_sum", previous != null ? previous.optLong("original_bonus_sum", sum) : sum)
                .put("original_difference", previous != null ? previous.optLong("original_difference", total - sum) : total - sum)
                .put("accepted", Math.abs(total - sum) <= ABS_STAT_TOLERANCE).put("source", source));
        } catch (JSONException ignored) { }
    }

    /** "41.0%" -> 410; anything but 1-4 digits without a leading zero, one decimal digit and '%' -> -1
     *  (e.g. "5.06%", "410", "00.6%"). */
    static long strictTenthsPct(String s) {
        if (s == null || !s.matches("(0|[1-9][0-9]{0,3})\\.[0-9]%")) return -1L;
        int dot = s.indexOf('.');
        return Long.parseLong(s.substring(0, dot)) * 10L + (s.charAt(dot + 1) - '0');
    }

    private static long parseTenthsPct(String s) {
        if (s == null || !s.endsWith("%")) return -1L;
        String num = s.substring(0, s.length() - 1).trim();
        int dot = num.indexOf('.');
        try {
            if (dot < 0) return Long.parseLong(num) * 10L;
            long whole = Long.parseLong(num.substring(0, dot));
            String frac = num.substring(dot + 1);
            long f = frac.isEmpty() ? 0L : (frac.charAt(0) - '0');
            return whole * 10L + f;
        } catch (Exception e) {
            return -1L;
        }
    }

    static boolean isStatPopupOccluded(Bitmap bm, SceneUiCnn.UiBox pbox) {
        if (bm == null || pbox == null) return true;
        int w = bm.getWidth(), h = bm.getHeight();
        float bw = pbox.x1 - pbox.x0, bh = pbox.y1 - pbox.y0;
        int x0 = Math.max(0, Math.round((pbox.x0 + 0.035f * bw) * w));
        int x1 = Math.min(w, Math.max(x0 + 4, Math.round((pbox.x1 - 0.035f * bw) * w)));
        int y0 = Math.max(0, Math.round((pbox.y0 + 0.035f * bh) * h));
        int y1 = Math.min(h, Math.max(y0 + 4, Math.round((pbox.y1 - 0.035f * bh) * h)));
        int rw = x1 - x0, rh = y1 - y0;
        int[] px = new int[rw * rh];
        bm.getPixels(px, 0, rw, x0, y0, rw, rh);

        int satCnt = 0, nearBlackCnt = 0;
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            int mx = Math.max(r, Math.max(g, b)), mn = Math.min(r, Math.min(g, b));
            if (mx - mn > 58) satCnt++;
            int luma = (299 * r + 587 * g + 114 * b) / 1000;
            if (luma < 40) nearBlackCnt++;
        }
        if (satCnt * 100 > px.length * 5 || nearBlackCnt * 100 > px.length * 5) {
            return true;
        }

        // Проверяем правую колонку чисел на плотную системную плашку громкости / тоста
        // (порог veryDark 22% исключает ложное срабатывание на чётком чёрном шрифте шапки 720x1560)
        int numColStart = Math.max(0, Math.round(0.60f * rw));
        int numColW = Math.max(1, rw - numColStart);
        int winH = Math.max(4, Math.round(0.22f * rh));
        for (int wy = 0; wy + winH <= rh; wy += Math.max(2, winH / 2)) {
            int dark = 0, veryDark = 0;
            int total = winH * numColW;
            for (int y = wy; y < wy + winH; y++) {
                int ro = y * rw;
                for (int x = numColStart; x < rw; x++) {
                    int c = px[ro + x];
                    int luma = (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
                    if (luma < 105) dark++;
                    if (luma < 44) veryDark++;
                }
            }
            if (dark * 100 >= total * 48 || veryDark * 100 >= total * 22) {
                return true;
            }
        }
        return false;
    }

    private static String[] canonicalPopupLabels(String statKey, int rowCount) {
        if ("leadership".equals(statKey) || rowCount <= 6) {
            return new String[]{
                "Лидерство",
                "Бонус уровня",
                "Бонус зданий",
                "Выживший",
                "Бонус технологий"
            };
        }
        if ("health".equals(statKey) && rowCount >= 10) {
            if (rowCount >= 11) {
                return new String[]{
                    "Общее Здоровье героя",
                    "Бонус уровня",
                    "Бонус звездного уровня",
                    "Бонус снаряжения",
                    "Бонус зданий",
                    "Бонус Ворона",
                    "Звездная система",
                    "Бонус Зала чести",
                    "Пробуждение героя",
                    "Эксклюзивное оружие",
                    "Выживший"
                };
            }
            return new String[]{
                "Общее Здоровье героя",
                "Бонус уровня",
                "Бонус звездного уровня",
                "Бонус снаряжения",
                "Бонус зданий",
                "Бонус Ворона",
                "Звездная система",
                "Бонус Зала чести",
                "Пробуждение героя",
                "Эксклюзивное оружие"
            };
        }
        if ("defense".equals(statKey) && rowCount == 9) {
            return new String[]{
                "Общая Защита героя",
                "Бонус уровня",
                "Бонус звездного уровня",
                "Бонус снаряжения",
                "Бонус зданий",
                "Бонус Ворона",
                "Звездная система",
                "Пробуждение героя",
                "Эксклюзивное оружие"
            };
        }
        String hdr = "Общая Атака героя";
        if ("health".equals(statKey)) hdr = "Общее Здоровье героя";
        else if ("defense".equals(statKey)) hdr = "Общая Защита героя";
        return new String[]{
            hdr,
            "Бонус уровня",
            "Бонус звездного уровня",
            "Бонус снаряжения",
            "Бонус зданий",
            "Бонус Ворона",
            "Звездная система",
            "Пробуждение героя",
            "Эксклюзивное оружие",
            "Выживший"
        };
    }

    /**
     * Обнаруживает сбой клиента Last Asylum после сетевого разрыва [-10013], когда у героя с высокой БМ
     * (>= 1.5 млн) серверная БМ остаётся прежней, а все глобальные бонусы аккаунта (Здания, Ворон,
     * Звёздная система, Технологии) обнуляются в памяти клиента — запрещает перезапись статов нулями.
     */
    static boolean isClientGlobalBonusDesynced(JSONObject popupData, String statKey, String heroBm) {
        if (popupData == null || heroBm == null) return false;
        long bmVal = 0L;
        for (int i = 0; i < heroBm.length(); i++) {
            char ch = heroBm.charAt(i);
            if (ch >= '0' && ch <= '9') bmVal = bmVal * 10L + (ch - '0');
        }
        if (bmVal < 1_500_000L) return false;
        JSONArray rows = popupData.optJSONArray("rows");
        if (rows == null || rows.length() < 4) return false;

        long bld = -1L, crow = -1L, starSys = -1L, tech = -1L;
        for (int i = 1; i < rows.length(); i++) {
            JSONObject r = rows.optJSONObject(i);
            if (r == null) continue;
            String lbl = r.optString("label", "");
            long v = r.optLong("value", -1L);
            if ("Бонус зданий".equals(lbl)) bld = v;
            else if ("Бонус Ворона".equals(lbl)) crow = v;
            else if ("Звездная система".equals(lbl)) starSys = v;
            else if ("Бонус технологий".equals(lbl)) tech = v;
        }
        if ("leadership".equals(statKey)) {
            return bld == 0L && tech == 0L;
        }
        if ("attack".equals(statKey) || "health".equals(statKey) || "defense".equals(statKey)) {
            return bld == 0L && crow == 0L && starSys == 0L;
        }
        return false;
    }

    JSONObject readVerifiedStatPopup(Bitmap bm, SceneUiCnn.UiBox pbox, String statKey) {
        int w = bm.getWidth(), h = bm.getHeight();
        float bw = pbox.x1 - pbox.x0;
        int x0 = Math.max(0, Math.round((pbox.x0 + 0.02f * bw) * w));
        int x1 = Math.min(w, Math.max(x0 + 4, Math.round((pbox.x1 - 0.02f * bw) * w)));
        int y0 = Math.max(0, Math.round(pbox.y0 * h));
        int y1 = Math.min(h, Math.max(y0 + 8, Math.round(pbox.y1 * h)));
        int rw = x1 - x0, rh = y1 - y0;
        int[] px = new int[rw * rh];
        bm.getPixels(px, 0, rw, x0, y0, rw, rh);

        List<float[]> rows = new ArrayList<float[]>();
        int inStart = -1;
        int lastActiveRy = -1;
        int minDarkPerRow = Math.max(3, Math.round(0.025f * rw));
        // В правой колонке цифр одиночный «0» или «1» на чётком 720x1560 даёт 2..7 тёмных пикселей по строке,
        // а сжатая подпись слева («Бонус звездного уровня») заканчивается на 5-6px выше низа цифры!
        int rightNumStart = Math.max(0, Math.round(0.55f * rw));
        int minRightDark = Math.max(2, Math.round(0.0050f * rw));
        int maxIntraGap = 1;
        int minRowH = Math.max(5, Math.round(0.006f * h));
        int padY = Math.max(2, Math.round(0.003f * h));
        for (int ry = 0; ry < rh; ry++) {
            int ro = ry * rw;
            int dark = 0, darkRight = 0;
            for (int cx = 0; cx < rw; cx++) {
                int c = px[ro + cx];
                int luma = (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
                if (luma < 158) dark++;
                if (cx >= rightNumStart && luma < 164) darkRight++;
            }
            if (dark >= minDarkPerRow || darkRight >= minRightDark) {
                if (inStart < 0) inStart = ry;
                lastActiveRy = ry;
            } else if (inStart >= 0 && (ry - lastActiveRy) > maxIntraGap) {
                int rEnd = lastActiveRy + 1;
                if (rEnd - inStart >= minRowH) {
                    rows.add(new float[]{
                        Math.max(y0, y0 + inStart - padY) / (float) h,
                        Math.min(y1, y0 + rEnd + padY) / (float) h
                    });
                }
                inStart = -1;
            }
        }
        if (inStart >= 0 && (lastActiveRy + 1 - inStart) >= minRowH) {
            rows.add(new float[]{
                Math.max(y0, y0 + inStart - padY) / (float) h,
                Math.min(y1, y0 + lastActiveRy + 1 + padY) / (float) h
            });
        }
        if (rows.size() < 4 || rows.size() > 12) {
            return null;
        }

        String[] labels = canonicalPopupLabels(statKey, rows.size());
        JSONArray items = new JSONArray();
        JSONArray formattedLines = new JSONArray();
        long totalVal = -1L;
        long bonusSum = 0L;
        long[] rowVals = new long[rows.size()];
        float[] rowConfs = new float[rows.size()];
        float[][] rowBoxes = new float[rows.size()][];

        for (int i = 0; i < rows.size(); i++) {
            float[] ry = rows.get(i);
            float[] nbox = tightPopupRightNumberBox(bm, pbox.x0, pbox.x1, ry[0], ry[1], y0 / (float) h, y1 / (float) h);
            rowBoxes[i] = nbox;
            RuTextOcrCnn.OcrLine numLine = ocrCnn.readDigitsInverted(bm, nbox[0], nbox[1], nbox[2], nbox[3]);
            String digits = numLine.digitsOnly();
            // Для узких одиночных цифр («0», «1») на чётком 720x1560 проверяем чуть более свободный бокс
            if (digits.isEmpty() || numLine.confidence < 0.85f) {
                float wx0 = Math.max(pbox.x0 + 0.48f * bw, nbox[0] - 0.005f);
                float wy0 = Math.max(y0 / (float) h, nbox[1] - 0.0025f);
                float wx1 = Math.min(pbox.x1 - 0.006f * bw, nbox[2] + 0.005f);
                float wy1 = Math.min(y1 / (float) h, nbox[3] + 0.0025f);
                RuTextOcrCnn.OcrLine alt = ocrCnn.readDigitsInverted(bm, wx0, wy0, wx1, wy1);
                String altDig = alt.digitsOnly();
                if (!altDig.isEmpty() && altDig.length() <= 10
                        && (digits.isEmpty() || alt.confidence > numLine.confidence + 0.02f)) {
                    numLine = alt;
                    digits = altDig;
                }
            }
            if (digits.isEmpty() || digits.length() > 10 || numLine.confidence < 0.52f) {
                return null;
            }
            long val;
            try {
                val = Long.parseLong(digits);
            } catch (NumberFormatException e) {
                return null;
            }
            rowVals[i] = val;
            if (i == 0) {
                totalVal = val;
            } else {
                bonusSum += val;
            }
            rowConfs[i] = numLine.confidence;
            String lbl = i < labels.length ? labels[i] : ("Строка #" + (i + 1));
            try {
                JSONObject rowObj = new JSONObject();
                rowObj.put("label", lbl);
                rowObj.put("value", val);
                rowObj.put("conf", Math.round(numLine.confidence * 1000.0) / 1000.0);
                items.put(rowObj);
                formattedLines.put(lbl + ": " + val);
            } catch (JSONException ignored) {
            }
        }

        if (totalVal < 0L) return null;
        // Player's absolute-stat tolerance is 0..4 inclusive. Never widen it to fit the observed sum.
        final long tol = ABS_STAT_TOLERANCE;
        recordStatSumCheck(statKey, totalVal, bonusSum, "stat_popup");
        if (Math.abs(bonusSum - totalVal) > tol && Math.abs(bonusSum - totalVal) <= 10L) return null;
        if (Math.abs(bonusSum - totalVal) > tol && rowBoxes[0] != null) {
            // 1) На 720x1560 тёмная верхняя кромка плашки может слиться с жирной шапкой r0 («350» -> «3560»)
            float[] nb0 = rowBoxes[0];
            float rSpan = nb0[3] - nb0[1];
            float trimY0 = nb0[1] + 0.12f * rSpan;
            float trimY1 = nb0[3] - 0.06f * rSpan;
            if (trimY1 > trimY0 + 0.006f) {
                RuTextOcrCnn.OcrLine retryLine = ocrCnn.readDigitsInverted(bm, nb0[0], trimY0, nb0[2], trimY1);
                String retryDigits = retryLine.digitsOnly();
                if (!retryDigits.isEmpty() && retryDigits.length() <= 10 && retryLine.confidence >= 0.65f) {
                    try {
                        long retryVal = Long.parseLong(retryDigits);
                        if (Math.abs(bonusSum - retryVal) <= tol) {
                            totalVal = retryVal;
                            rowVals[0] = retryVal;
                            rowConfs[0] = retryLine.confidence;
                            String lbl0 = labels.length > 0 ? labels[0] : "Строка #1";
                            JSONObject rowObj0 = new JSONObject();
                            rowObj0.put("label", lbl0);
                            rowObj0.put("value", retryVal);
                            rowObj0.put("conf", Math.round(retryLine.confidence * 1000.0) / 1000.0);
                            items.put(0, rowObj0);
                            formattedLines.put(0, lbl0 + ": " + retryVal);
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
        }
        if (Math.abs(bonusSum - totalVal) > tol) {
            // 2) Если одна из строк бонусов прочитана с пограничным кропом (например «9» -> «8»),
            // пробуем альтернативный отступ для каждой строки и принимаем, только если сумма сошлась в пределах ABS_STAT_TOLERANCE!
            for (int i = 1; i < rows.size(); i++) {
                float[] nb = rowBoxes[i];
                if (nb == null) continue;
                float[][] variants = {
                    {nb[0] - 0.004f, nb[1] + 0.0015f, nb[2] + 0.004f, nb[3] - 0.0015f},
                    {nb[0] - 0.006f, nb[1] - 0.0020f, nb[2] + 0.006f, nb[3] + 0.0020f}
                };
                boolean fixed = false;
                for (int v = 0; v < variants.length && !fixed; v++) {
                    float[] vb = variants[v];
                    RuTextOcrCnn.OcrLine alt = ocrCnn.readDigitsInverted(bm, vb[0], vb[1], vb[2], vb[3]);
                    String altDig = alt.digitsOnly();
                    if (!altDig.isEmpty() && altDig.length() <= 10 && alt.confidence >= 0.65f) {
                        try {
                            long altVal = Long.parseLong(altDig);
                            long candSum = bonusSum - rowVals[i] + altVal;
                            if (Math.abs(candSum - totalVal) <= tol) {
                                bonusSum = candSum;
                                rowVals[i] = altVal;
                                rowConfs[i] = alt.confidence;
                                String lbl = i < labels.length ? labels[i] : ("Строка #" + (i + 1));
                                JSONObject rowObj = new JSONObject();
                                rowObj.put("label", lbl);
                                rowObj.put("value", altVal);
                                rowObj.put("conf", Math.round(alt.confidence * 1000.0) / 1000.0);
                                items.put(i, rowObj);
                                formattedLines.put(i, lbl + ": " + altVal);
                                fixed = true;
                            }
                        } catch (Exception ignored) {
                        }
                    }
                }
                if (Math.abs(bonusSum - totalVal) <= tol) break;
            }
        }
        if (Math.abs(bonusSum - totalVal) > tol) {
            return null;
        }
        recordStatSumCheck(statKey, totalVal, bonusSum, "stat_popup");
        float minConf = 1f;
        for (int i = 0; i < rowConfs.length; i++) {
            minConf = Math.min(minConf, rowConfs[i]);
        }

        JSONObject out = new JSONObject();
        try {
            out.put("total", totalVal);
            out.put("bonus_sum", bonusSum);
            out.put("min_conf", Math.round(minConf * 1000.0) / 1000.0);
            out.put("rows", items);
            out.put("lines", formattedLines);
        } catch (JSONException ignored) {
        }
        return out;
    }

    /**
     * Выделяет точный прямоугольник [x0, y0, x1, y1] правого числа строки STAT_POPUP
     * строго внутри полосы строки [ry0 .. ry1] (которая уже включает правую колонку цифр + padY),
     * не залезая в соседние строки сверху/снизу.
     */
    private static float[] tightPopupRightNumberBox(Bitmap bm, float px0, float px1,
                                                    float ry0, float ry1, float minPopY, float maxPopY) {
        int w = bm.getWidth(), h = bm.getHeight();
        float bw = px1 - px0;
        int minX = Math.max(0, Math.round((px0 + 0.580f * bw) * w));
        int maxX = Math.min(w, Math.max(minX + 4, Math.round((px1 - 0.012f * bw) * w)));
        int popY0 = Math.max(0, Math.round(minPopY * h));
        int popY1 = Math.min(h, Math.round(maxPopY * h));
        int sy0 = Math.max(popY0, Math.round(ry0 * h));
        int sy1 = Math.min(popY1, Math.max(sy0 + 2, Math.round(ry1 * h)));
        int sw = maxX - minX, sh = sy1 - sy0;
        int[] px = new int[sw * sh];
        bm.getPixels(px, 0, sw, minX, sy0, sw, sh);

        int maxGap = Math.max(4, Math.round(0.024f * bw * w));
        int lastX = -1, firstX = -1, gap = 0;
        for (int cx = sw - 1; cx >= 0; cx--) {
            int dark = 0;
            for (int y = 0; y < sh; y++) {
                int c = px[y * sw + cx];
                int luma = (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
                if (luma < 158) dark++;
            }
            if (dark >= 2) {
                if (lastX < 0) lastX = minX + cx;
                firstX = minX + cx;
                gap = 0;
            } else if (lastX >= 0) {
                gap++;
                if (gap > maxGap) break;
            }
        }
        if (lastX < 0) {
            return new float[]{px0 + 0.65f * bw, ry0, px1 - 0.015f * bw, ry1};
        }

        // Вертикальные границы чернил самой цифры строго внутри полосы [sy0 .. sy1]
        int relX0 = Math.max(0, firstX - minX);
        int relX1 = Math.min(sw, lastX - minX + 1);
        int topInk = -1, botInk = -1;
        for (int y = 0; y < sh; y++) {
            int dark = 0;
            for (int cx = relX0; cx < relX1; cx++) {
                int c = px[y * sw + cx];
                int luma = (299 * ((c >> 16) & 255) + 587 * ((c >> 8) & 255) + 114 * (c & 255)) / 1000;
                if (luma < 162) dark++;
            }
            if (dark >= 1) {
                if (topInk < 0) topInk = sy0 + y;
                botInk = sy0 + y;
            }
        }
        int padX = Math.max(3, Math.round(0.010f * w));
        int padY = Math.max(2, Math.round(0.003f * h));
        float outY0 = topInk >= 0 ? Math.max(sy0, topInk - padY) / (float) h : ry0;
        float outY1 = botInk >= 0 ? Math.min(sy1, botInk + 1 + padY) / (float) h : ry1;
        return new float[]{
            Math.max(0, firstX - padX) / (float) w,
            outY0,
            Math.min(w, lastX + padX) / (float) w,
            outY1
        };
    }

    private JSONArray readLinesInRegion(Bitmap bm, float x0, float y0, float x1, float y1, int numBands) {
        JSONArray arr = new JSONArray();
        float step = (y1 - y0) / Math.max(1, numBands);
        for (int i = 0; i < numBands; i++) {
            float by0 = y0 + i * step;
            float by1 = Math.min(1f, by0 + step * 1.12f);
            RuTextOcrCnn.OcrLine line = ocrCnn.readBox(bm, x0, by0, x1, by1);
            if (!line.rawText.isEmpty() && line.confidence >= 0.50f) {
                arr.put(line.rawText);
            }
        }
        return arr;
    }

    private void readDialogLinesInto(Bitmap bm, String fieldKey, float y0, float y1, int numBands) {
        if (curHeroObs == null) return;
        try {
            curHeroObs.put(fieldKey, readLinesInRegion(bm, 0.08f, y0, 0.92f, y1, numBands));
        } catch (JSONException ignored) {
        }
    }

    private void recordSubTabLines(Bitmap bm, String tabKey) {
        if (curHeroObs == null) return;
        try {
            if (!curHeroObs.has("subtabs")) curHeroObs.put("subtabs", new JSONObject());
            curHeroObs.getJSONObject("subtabs").put(tabKey, readLinesInRegion(bm, 0.08f, 0.56f, 0.92f, 0.80f, 4));
        } catch (JSONException ignored) {
        }
    }

    /** Число нижних вкладок для выбора следующей. Текущий кадр важнее; если панель вкладок не читается
     * (размытие, ледяная рамка на 720x1560), берётся число с карточки этого же героя. Только у UR-героя
     * неизвестное число там, где от него зависит, открывать ли «Пробуждение» (decisive), — стоп (-1): раньше
     * считалось «3», и вкладка молча пропускалась. Для «Звёзд»/«Навыка» — прежнее значение 3. */
    private int heroTabCount(int[][] tabs, boolean decisive) {
        if (tabs != null && (tabs.length == 3 || tabs.length == 4)) {
            if (curHeroTabCount < 0 || "UR".equals(curHeroRarity)) curHeroTabCount = tabs.length;
            return tabs.length;
        }
        if (curHeroTabCount > 0) return curHeroTabCount;
        return decisive && "UR".equals(curHeroRarity) ? -1 : (tabs != null ? tabs.length : 3);
    }

    /** Все UR-герои: в записи явно указано, есть ли эксклюзивное оружие (не только когда оно есть). */
    private void putExclusiveWeaponStatus(boolean present, String method) {
        if (curHeroObs == null) return;
        try {
            curHeroObs.put("exclusive_weapon", new JSONObject().put("present", present).put("method", method));
        } catch (JSONException ignored) {}
    }

    /** Все UR-герои: в записи явно указано, есть ли вкладка «Пробуждение», открыта ли она и какой уровень.
     * Нет вкладки — «present:false», чтобы при её появлении кэш не пропустил героя (VerifiedEquipmentCache). */
    private void putUrAwakenStatus() {
        if (curHeroObs == null || !"UR".equals(curHeroRarity)) return;
        try {
            boolean present = curHeroTabCount == 4 || curHeroAwakenTabVisited || curHeroObs.has("awaken_level");
            JSONObject st = new JSONObject().put("present", present).put("tab_count", curHeroTabCount)
                .put("visited", curHeroAwakenTabVisited);
            if (curHeroObs.has("awaken_level")) st.put("level", curHeroObs.optInt("awaken_level"));
            st.put("level_read", !present || curHeroObs.has("awaken_level"));
            curHeroObs.put("awaken_tab", st);
            if (!curHeroObs.has("exclusive_weapon"))
                putExclusiveWeaponStatus(curHeroHasExclWeapon, curHeroHasExclWeapon ? "card_slot" : "card_no_slot_single_capture");
        } catch (JSONException ignored) {}
    }

    private void recordHeroAwakenTab(Bitmap bm) {
        if (curHeroObs == null) return;
        int awkLv = EquipmentTable.readHeroAwakenLevel(bm);
        if (awkLv >= 0) {
            try {
                curHeroObs.put("awaken_level", awkLv);
            } catch (JSONException ignored) {
            }
        }
    }

    private String readSlotBadgeLevel(Bitmap bm, float[] slotBox) {
        // Only template reads are trusted. The card badge level is a cache key
        // (maySkipSlot/maySkipHero) and must later equal the dialog level, so an empty
        // result (open the item dialog) is always safer than a guess. The former CNN /
        // DigitOcr fallbacks were wrong on 239 of 244 real slots where they decided
        // (mini-JPEG cards: Lv.44 -> "4"/"45", Lv.60 -> "40"/"1"); a stale cached Lv.4 was
        // then accepted for a Lv.44 item. On native captures (1080 and downscaled to the
        // 720 capture width) the template reads every badge at reject <= 16.3.
        float[] cleanRej = new float[1];
        String cleanLv = EquipmentTable.readBadgeLevelClean(bm, slotBox, false, cleanRej);
        String clean = VerifiedEquipmentCache.normalizeBadgeLevel(cleanLv);
        if (!clean.isEmpty() && cleanRej[0] <= 22.5f) return clean;
        // Two independent template readers agreeing, both at reject <= 30: the 720x1552
        // lesson video card (Lv.60 at 24.4/20.4 and 22.5/16.5). No false agreement at <= 30
        // on 324 mini-JPEG slot reads; the first one appears at 35 — keep the margin.
        if (!clean.isEmpty() && cleanRej[0] <= 30f) {
            float sx0 = slotBox[0], sy0 = slotBox[1], sw = slotBox[2] - sx0, sh = slotBox[3] - sy0;
            float[] rej = new float[1];
            String digits = DigitOcr.read(bm, sx0 + 0.48f * sw, sy0 + 0.04f * sh, sx0 + 0.80f * sw, sy0 + 0.27f * sh, 1, rej);
            if (rej[0] <= 30f && clean.equals(VerifiedEquipmentCache.normalizeBadgeLevel(digits))) return clean;
        }
        return "";
    }

    /**
     * Определяет, надет ли предмет в слот экипировки открытого героя:
     * любой надетый предмет (даже Lv.0) имеет белую надпись «Lv.N» сверху и цветной фон редкости (std >= 34),
     * тогда как пустой слот имеет 0 белых пикселей в зоне бейджа и однотонный серо-голубой силуэт (std < 30).
     */
    private static boolean isSlotEquipped(Bitmap bm, float[] slotBox, String badgeLv) {
        if (badgeLv != null && !badgeLv.isEmpty()) return true;
        int w = bm.getWidth(), h = bm.getHeight();
        float sx0 = slotBox[0], sy0 = slotBox[1], sx1 = slotBox[2], sy1 = slotBox[3];
        float sw = sx1 - sx0, sh = sy1 - sy0;

        int bx0 = Math.max(0, Math.round((sx0 + 0.18f * sw) * w));
        int bx1 = Math.min(w, Math.round((sx0 + 0.82f * sw) * w));
        int by0 = Math.max(0, Math.round((sy0 + 0.03f * sh) * h));
        int by1 = Math.min(h, Math.round((sy0 + 0.28f * sh) * h));
        int bw = Math.max(1, bx1 - bx0), bh = Math.max(1, by1 - by0);
        int[] bpx = new int[bw * bh];
        bm.getPixels(bpx, 0, bw, bx0, by0, bw, bh);
        int whiteCnt = 0;
        for (int i = 0; i < bpx.length; i++) {
            int c = bpx[i];
            int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
            if (r > 200 && g > 200 && b > 200) whiteCnt++;
        }
        float badgeWhiteFrac = whiteCnt / (float) Math.max(1, bpx.length);
        if (badgeWhiteFrac >= 0.008f) return true;

        int cx0 = Math.max(0, Math.round((sx0 + 0.20f * sw) * w));
        int cx1 = Math.min(w, Math.round((sx0 + 0.80f * sw) * w));
        int cy0 = Math.max(0, Math.round((sy0 + 0.24f * sh) * h));
        int cy1 = Math.min(h, Math.round((sy0 + 0.80f * sh) * h));
        int cw = Math.max(1, cx1 - cx0), ch = Math.max(1, cy1 - cy0);
        int[] cpx = new int[cw * ch];
        bm.getPixels(cpx, 0, cw, cx0, cy0, cw, ch);
        double sum = 0.0, sumSq = 0.0, rSum = 0.0, bSum = 0.0;
        int n = Math.max(1, cpx.length * 3);
        for (int i = 0; i < cpx.length; i++) {
            int c = cpx[i];
            int r = (c >> 16) & 0xff, g = (c >> 8) & 0xff, b = c & 0xff;
            rSum += r;
            bSum += b;
            sum += r + g + b;
            sumSq += r * r + g * g + b * b;
        }
        double mean = sum / n;
        double std = Math.sqrt(Math.max(0.0, (sumSq / n) - mean * mean));
        // Пустой слот игры всегда имеет серо-голубой силуэт (std ∈ [12..30], B - R >= 10);
        // плоская плашка/перекрытие (std < 8 или B - R < 10) НЕ считается пустым слотом!
        if (std < 8.0 || (bSum - rSum) < cpx.length * 10.0) return true;
        return std >= 31.5;
    }

    /**
     * Локализует центральный золотой слот эксклюзивного оружия (например, «Багровый двуручник» у Даскала):
     * x ∈ [0.38, 0.62], y ∈ [0.31, 0.46] на 16:9 или [0.41, 0.55] на вытянутых экранах.
     * Возвращает null для героев без надетого эксклюзивного оружия (100% точность и полнота на всех 31 карточках).
     */
    static float[] locateExclusiveWeaponSlot(Bitmap bm) {
        int w = bm.getWidth(), h = bm.getHeight();
        boolean is169 = (w / (float) h) > 0.51f;
        int ax0 = Math.round(0.38f * w), ax1 = Math.round(0.62f * w);
        int ay0 = Math.round((is169 ? 0.31f : 0.41f) * h);
        int ay1 = Math.round((is169 ? 0.46f : 0.55f) * h);
        int sw = Math.max(4, ax1 - ax0), sh = Math.max(4, ay1 - ay0);
        int[] px = new int[sw * sh];
        bm.getPixels(px, 0, sw, ax0, ay0, sw, sh);

        boolean[] gold = new boolean[sw * sh];
        int[] rowHits = new int[sh];
        int[] colHits = new int[sw];
        for (int r = 0; r < sh; r++) {
            int ro = r * sw;
            for (int c = 0; c < sw; c++) {
                int rgb = px[ro + c];
                int R = (rgb >> 16) & 255, G = (rgb >> 8) & 255, B = rgb & 255;
                if (R >= 195 && G >= 135 && B <= 115 && (R - B) >= 100) {
                    gold[ro + c] = true;
                    rowHits[r]++;
                    colHits[c]++;
                }
            }
        }
        int ry0 = -1, ry1 = -1, rx0 = -1, rx1 = -1;
        for (int r = 0; r < sh; r++) {
            if (rowHits[r] * 100 >= sw * 28) {
                if (ry0 < 0) ry0 = r;
                ry1 = r;
            }
        }
        for (int c = 0; c < sw; c++) {
            if (colHits[c] * 100 >= sh * 28) {
                if (rx0 < 0) rx0 = c;
                rx1 = c;
            }
        }
        if (ry0 < 0 || rx0 < 0 || ry1 <= ry0 + 4 || rx1 <= rx0 + 4) return null;

        float bw = (rx1 - rx0) / (float) w;
        float bh = (ry1 - ry0) / (float) h;
        if (bw < 0.10f || bw > 0.21f || bh < 0.055f || bh > 0.13f) return null;

        int subH = ry1 - ry0 + 1, subW = rx1 - rx0 + 1;
        int by = Math.max(2, subH / 7), bx = Math.max(2, subW / 7);
        int topCnt = 0, botCnt = 0, leftCnt = 0, rightCnt = 0;
        for (int r = 0; r < by; r++) {
            for (int c = rx0; c <= rx1; c++) {
                if (gold[(ry0 + r) * sw + c]) topCnt++;
                if (gold[(ry1 - r) * sw + c]) botCnt++;
            }
        }
        for (int r = ry0; r <= ry1; r++) {
            for (int c = 0; c < bx; c++) {
                if (gold[r * sw + (rx0 + c)]) leftCnt++;
                if (gold[r * sw + (rx1 - c)]) rightCnt++;
            }
        }
        float topFrac = topCnt / (float) (by * subW);
        float botFrac = botCnt / (float) (by * subW);
        float leftFrac = leftCnt / (float) (subH * bx);
        float rightFrac = rightCnt / (float) (subH * bx);
        if (Math.min(Math.min(topFrac, botFrac), Math.min(leftFrac, rightFrac)) < 0.15f) return null;

        return new float[]{
            (ax0 + rx0) / (float) w,
            (ay0 + ry0) / (float) h,
            (ax0 + rx1) / (float) w,
            (ay0 + ry1) / (float) h
        };
    }

    /**
     * Находит сегментированную верхнюю полосу вкладок «Улучшить | Повысить» в окне UR-снаряжения
     * по лево-правой цветовой асимметрии (активная половина небесно-голубая, неактивная — серая, |asym| >= 35).
     * На SSR/SR-предметах без верхних вкладок возвращает null (|asym| < 12).
     * Возвращает float[]{tapX, tapY, promoteAlreadyActive ? 1f : 0f}.
     */
    static float[] locateEquipUpperPromoteTab(Bitmap bm) {
        int w = bm.getWidth(), h = bm.getHeight();
        boolean is169 = (w / (float) h) > 0.51f;
        int y0 = Math.round((is169 ? 0.27f : 0.33f) * h);
        int y1 = Math.round((is169 ? 0.35f : 0.41f) * h);
        int lx0 = Math.round(0.10f * w), lx1 = Math.round(0.46f * w);
        int rx0 = Math.round(0.54f * w), rx1 = Math.round(0.90f * w);
        int lw = Math.max(1, lx1 - lx0), rw = Math.max(1, rx1 - rx0);

        int[] rowBuf = new int[w];
        float bestAsym = 0f;
        int bestY = -1;
        for (int y = y0; y < y1; y++) {
            bm.getPixels(rowBuf, 0, w, 0, y, w, 1);
            float lSum = 0f, rSum = 0f;
            for (int x = lx0; x < lx1; x++) {
                int c = rowBuf[x];
                lSum += ((c & 255) - ((c >> 16) & 255));
            }
            for (int x = rx0; x < rx1; x++) {
                int c = rowBuf[x];
                rSum += ((c & 255) - ((c >> 16) & 255));
            }
            float asym = (lSum / lw) - (rSum / rw);
            if (Math.abs(asym) > Math.abs(bestAsym)) {
                bestAsym = asym;
                bestY = y;
            }
        }
        if (Math.abs(bestAsym) < 35f || bestY < 0) return null;
        return new float[]{0.72f, bestY / (float) h, bestAsym < 0f ? 1f : 0f};
    }

    static int rarityRank(String r) {
        if ("UR".equals(r)) return 3;
        if ("SSR".equals(r)) return 2;
        if ("SR".equals(r)) return 1;
        return 0;
    }

    /** Надпись с карточки принимается, только если она не ниже табличной редкости героя. */
    static String acceptCardRarity(String badge, String tableRarity) {
        int b = rarityRank(badge);
        if (b == 0) return null;
        int t = rarityRank(tableRarity);
        return (t == 0 || b >= t) ? badge : null;
    }

    private static float[][] resolveFourEquipSlots(Bitmap bm, SceneUiCnn.SceneResult sr) {
        return EquipmentTable.refineFourSlotSquares(bm);
    }

    private static float tabCenterNormX(Bitmap bm, int[][] tabs, int idx) {
        if (tabs != null && idx >= 0 && idx < tabs.length) {
            return 0.5f * (tabs[idx][0] + tabs[idx][1]) / Math.max(1f, (float) bm.getWidth());
        }
        float[] fallback3 = {0.18f, 0.50f, 0.82f};
        return fallback3[Math.min(idx, 2)];
    }

    /** Панель вкладок на этом кадре не читается, но у героя их 4 (прочитано на его карточке): центры кнопок
     * 4-вкладочной панели (Шэдоу 14.12: 0.148/0.383/0.617/0.849). */
    private float tabCenterNormX(Bitmap bm, int[][] tabs, int idx, int knownCount) {
        if (tabs == null && knownCount == 4) {
            float[] fallback4 = {0.15f, 0.383f, 0.617f, 0.85f};
            return fallback4[Math.max(0, Math.min(idx, 3))];
        }
        return tabCenterNormX(bm, tabs, idx);
    }

    private static boolean isAllTabBright(Bitmap bm, SceneUiCnn.UiBox tabBox) {
        float x0 = tabBox != null ? tabBox.x0 : 0.04f;
        float y0 = tabBox != null ? tabBox.y0 : 0.07f;
        float x1 = tabBox != null ? tabBox.x1 : 0.24f;
        float y1 = tabBox != null ? tabBox.y1 : 0.12f;
        int ax0 = Math.max(0, Math.round(x0 * bm.getWidth()));
        int ay0 = Math.max(0, Math.round(y0 * bm.getHeight()));
        int sw = Math.max(1, Math.min(bm.getWidth(), Math.round(x1 * bm.getWidth())) - ax0);
        int sh = Math.max(1, Math.min(bm.getHeight(), Math.round(y1 * bm.getHeight())) - ay0);
        int[] buf = new int[sw * sh];
        bm.getPixels(buf, 0, sw, ax0, ay0, sw, sh);
        int bright = 0;
        for (int i = 0; i < buf.length; i++) {
            int c = buf[i];
            int r = (c >> 16) & 255, g = (c >> 8) & 255, b = c & 255;
            if (r >= 175 && g >= 165 && b >= 145) bright++;
        }
        return bright * 100 >= buf.length * 28;
    }

    /** Кодирует под-область Bitmap в валидный RGB PNG без зависимости от android.graphics.Bitmap.compress (работает и в чистом JVM!). */
    static byte[] encodeSubBitmapPng(Bitmap bm, float x0, float y0, float x1, float y1) {
        int ax0 = Math.max(0, Math.round(x0 * bm.getWidth()));
        int ay0 = Math.max(0, Math.round(y0 * bm.getHeight()));
        int ax1 = Math.min(bm.getWidth(), Math.max(ax0 + 4, Math.round(x1 * bm.getWidth())));
        int ay1 = Math.min(bm.getHeight(), Math.max(ay0 + 4, Math.round(y1 * bm.getHeight())));
        int w = ax1 - ax0, h = ay1 - ay0;
        int[] px = new int[w * h];
        bm.getPixels(px, 0, w, ax0, ay0, w, h);

        byte[] rawScanlines = new byte[h * (1 + w * 3)];
        int pos = 0;
        for (int y = 0; y < h; y++) {
            rawScanlines[pos++] = 0; // filter None
            for (int x = 0; x < w; x++) {
                int c = px[y * w + x];
                rawScanlines[pos++] = (byte) ((c >> 16) & 255);
                rawScanlines[pos++] = (byte) ((c >> 8) & 255);
                rawScanlines[pos++] = (byte) (c & 255);
            }
        }
        Deflater deflater = new Deflater(Deflater.BEST_SPEED);
        ByteArrayOutputStream idatBos = new ByteArrayOutputStream();
        try {
            deflater.setInput(rawScanlines);
            deflater.finish();
            byte[] dbuf = new byte[4096];
            while (!deflater.finished()) {
                int n = deflater.deflate(dbuf);
                if (n > 0) idatBos.write(dbuf, 0, n);
            }
        } finally {
            deflater.end();
        }

        ByteArrayOutputStream png = new ByteArrayOutputStream();
        png.write(new byte[]{(byte) 137, 80, 78, 71, 13, 10, 26, 10}, 0, 8);
        ByteBuffer ihdr = ByteBuffer.allocate(13).order(ByteOrder.BIG_ENDIAN);
        ihdr.putInt(w).putInt(h).put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
        writePngChunk(png, "IHDR", ihdr.array());
        writePngChunk(png, "IDAT", idatBos.toByteArray());
        writePngChunk(png, "IEND", new byte[0]);
        return png.toByteArray();
    }

    private static void writePngChunk(ByteArrayOutputStream out, String type, byte[] data) {
        byte[] tBytes = type.getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        ByteBuffer lenBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(data.length);
        out.write(lenBuf.array(), 0, 4);
        out.write(tBytes, 0, 4);
        if (data.length > 0) out.write(data, 0, data.length);
        CRC32 crc = new CRC32();
        crc.update(tBytes);
        if (data.length > 0) crc.update(data);
        ByteBuffer crcBuf = ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt((int) crc.getValue());
        out.write(crcBuf.array(), 0, 4);
    }

    private static String formatSeen(SceneUiCnn.SceneResult sr) {
        return "scene=" + sr.scene + " (p=" + Float.toString(sr.sceneConfidence) + ")"
            + ", topBanner=" + fmt2(sr.flag("overlay_top_banner"))
            + ", errModal=" + sr.hasBlockingErrorModal()
            + ", systemHelperCnn=" + Float.toString(sr.flag("overlay_system_or_helper"))
            + ", helperPixels=" + sr.helperOverlayDetected
            + ", errorModalCnn=" + Float.toString(sr.flag("overlay_error_modal"));
    }

    private static String fmt2(float v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
