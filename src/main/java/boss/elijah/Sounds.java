package boss.elijah;

/** Length of each music track, so it can be restarted when it ends. */
final class Sounds {
    static int ticks(String track) {
        return switch (track) {
            case "phase_one" -> 6105;
            case "phase_two_intro" -> 4239;
            case "phase_two" -> 4679;
            case "hard_one" -> 2697;
            case "hard_two" -> 3450;
            case "hard_three" -> 2931;
            default -> 20 * 200;
        };
    }
}
