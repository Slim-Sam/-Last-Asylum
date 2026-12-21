package ru.doublejoy.asylumhelper;

import android.graphics.Bitmap;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Slot;
import ru.doublejoy.asylumhelper.EquipmentTransferPlan.Snapshot;

/**
 * Android-side reader behind the equipment transfer (step: recognition only,
 * never taps, never writes). One hero-card frame -> hero observation via
 * {@code HeroIdCnn.identifyPersonalCard} + four slot observations via
 * {@code EquipmentTable.analyzeSlotIcon} over {@code refineFourSlotSquares}.
 *
 * Layout tl/bl/tr/br = меч/перчатки/броня/сапоги (ЗНАНИЯ/34: слева оружие и
 * перчатки, справа броня и сапоги). EMPTY only when the icon is definitely
 * empty and confident; OCCUPIED only when the icon resolved to a table entry;
 * anything else stays UNKNOWN and {@link #snapshot} refuses to build.
 *
 * itemRef = "sg:" + first 16 hex of SHA-256 over the 48-dim slot-icon
 * signature: stable for the same pixels in the same slot key across frames
 * (every move keeps the slot key), so {@code EquipmentTransferPlan.Gate} can
 * re-derive it from a fresh snapshot. Two visually identical items collide
 * and Snapshot stops as ambiguous — they cannot be told apart on screen.
 * Live corroboration is {@code EquipmentRunner}'s whole-inventory
 * before/after check, never this class.
 */
final class EquipmentScreenReader {
    /** SLOT_KEYS = {tl, bl, tr, br}. */
    static final Slot[] SLOT_BY_INDEX = {
            Slot.SWORD, // tl — слева сверху
            Slot.GLOVES, // bl — слева снизу
            Slot.ARMOR,  // tr — справа сверху
            Slot.BOOTS,  // br — справа снизу
    };

    static final class CardRead {
        final EquipmentScreenAdapter.HeroObservation hero;
        final List<EquipmentScreenAdapter.SlotObservation> slots;
        final float[][] slotBoxes;

        CardRead(EquipmentScreenAdapter.HeroObservation hero,
                 List<EquipmentScreenAdapter.SlotObservation> slots, float[][] slotBoxes) {
            this.hero = hero;
            this.slots = slots;
            this.slotBoxes = slotBoxes;
        }
    }

    private EquipmentScreenReader() {}

    /**
     * Reads one hero-card frame. Stops on a missing frame/model or an
     * unrecognized hero (caller thresholds, never looser than the adapter
     * contract). Slots may come back UNKNOWN — only {@link #snapshot} turns
     * a CardRead into verified plan input and refuses UNKNOWN there.
     */
    static CardRead readCard(HeroIdCnn heroCnn, Bitmap bm, float minConf, float minMargin,
                             boolean topBannerOccluded) {
        if (heroCnn == null || bm == null)
            throw new EquipmentScreenAdapter.Stopped("Нет модели героя или кадра для чтения");
        HeroIdCnn.HeroMatch m = heroCnn.identifyPersonalCard(bm);
        EquipmentScreenAdapter.HeroObservation hero = new EquipmentScreenAdapter.HeroObservation(
                m.nameRu, m.classIdx, m.confidence, m.margin);
        if (!EquipmentScreenAdapter.isHeroKnown(hero, minConf, minMargin))
            throw new EquipmentScreenAdapter.Stopped("Герой по иконке не распознан ("
                    + (m.nameRu == null ? "?" : m.nameRu)
                    + ", conf=" + m.confidence + ", margin=" + m.margin + ")");
        float[][] boxes = EquipmentTable.refineFourSlotSquares(bm);
        if (boxes == null || boxes.length != 4)
            throw new EquipmentScreenAdapter.Stopped("Разметка четырёх слотов не найдена");
        List<EquipmentScreenAdapter.SlotObservation> slots = new ArrayList<>(4);
        for (int i = 0; i < 4; i++) {
            EquipmentTable.IconRead ir = EquipmentTable.analyzeSlotIcon(bm, i, boxes[i], topBannerOccluded);
            Slot slot = SLOT_BY_INDEX[i];
            if (ir.definitelyEmpty && ir.confident) {
                slots.add(EquipmentScreenAdapter.SlotObservation.empty(slot));
            } else if (ir.equipped && ir.confident && ir.primary != null) {
                slots.add(EquipmentScreenAdapter.SlotObservation.occupied(slot, itemRef(bm, boxes[i])));
            } else {
                slots.add(EquipmentScreenAdapter.SlotObservation.unknown(slot));
            }
        }
        return new CardRead(hero, slots, boxes);
    }

    /**
     * Verified snapshot for the plan/gate: re-checks the hero against the
     * adapter contract (MIN_CONFIDENCE/MIN_MARGIN, never looser than what
     * readCard accepted) and refuses UNKNOWN slots, incomplete layouts and
     * duplicate refs (visually identical items).
     */
    static Snapshot snapshot(CardRead read, String session, long sequence) {
        if (read == null) throw new EquipmentScreenAdapter.Stopped("Нет чтения карточки");
        return EquipmentScreenAdapter.buildSnapshot(session, sequence, read.hero, read.slots,
                EquipmentScreenAdapter.MIN_CONFIDENCE, EquipmentScreenAdapter.MIN_MARGIN);
    }

    /** Session-local item ref derived from the normalized slot-icon signature. */
    static String itemRef(Bitmap bm, float[] box) {
        if (bm == null || box == null)
            throw new EquipmentScreenAdapter.Stopped("Нет кадра или рамки слота");
        float[] sig = VerifiedEquipmentCache.computeSlotIconSignature(bm, box[0], box[1], box[2], box[3]);
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (float v : sig) {
                int bits = Float.floatToIntBits(v);
                md.update((byte) (bits >>> 24));
                md.update((byte) (bits >>> 16));
                md.update((byte) (bits >>> 8));
                md.update((byte) bits);
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder("sg:");
            for (int i = 0; i < 8; i++) sb.append(String.format(Locale.ROOT, "%02x", d[i] & 255));
            return sb.toString();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new AssertionError(e);
        }
    }
}
