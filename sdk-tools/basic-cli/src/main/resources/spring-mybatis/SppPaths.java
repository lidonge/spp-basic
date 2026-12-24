/** The checked link of a participant path: the value itself, or the PARTICIPANT_MISSING rejection when it is empty. */
public final class SppPaths {
    private SppPaths() { }

    public static <T> T required(T link) {
        if (link == null) throw missing();
        return link;
    }

    private static BusinessException missing() { return new BusinessException("PARTICIPANT_MISSING"); }
}
