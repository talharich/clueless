package pk.clueless.eval;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.TreeMap;

/**
 * One measure over some photos, always with the context it needs: right out of total, the average
 * over provinces (each province's share right, every province counted once, so a province with most
 * of the photos cannot hide the others), and a 95% range from resampling whole uploaders.
 *
 * <p>Photos by one uploader (one camera, a few roads) are not independent, so uploaders, not
 * photos, are drawn with replacement, {@value #DRAWS} times; the middle 95% of the results is the
 * range. The random seed is fixed, so the same photos always give the same range. Immutable.
 *
 * @param right           how many photos are right
 * @param total           how many photos were scored
 * @param provinceAverage the average over provinces, 0 to 1; 0 with no photos
 * @param low             the low end of the 95% range of right / total, 0 to 1
 * @param high            its high end
 * @param uploaders       how many different uploaders the photos have
 */
public record Score(int right, int total, double provinceAverage, double low, double high, int uploaders) {

    /** How many times the uploaders are resampled. */
    public static final int DRAWS = 2000;
    private static final long SEED = 20261223L;

    /**
     * One scored photo.
     *
     * @param province its true province; not null
     * @param uploader who took it; not null
     * @param right    whether the answer was right
     */
    public record Item(String province, String uploader, boolean right) {
        /** @throws NullPointerException if province or uploader is null */
        public Item {
            Objects.requireNonNull(province, "province");
            Objects.requireNonNull(uploader, "uploader");
        }
    }

    /**
     * Scores some photos.
     *
     * @param items the photos; not null, no null elements; may be empty
     * @return the score; all zeros with no photos; never null
     * @throws NullPointerException if items or an element is null
     */
    public static Score of(List<Item> items) {
        List<Item> all = List.copyOf(items);
        if (all.isEmpty()) {
            return new Score(0, 0, 0, 0, 0, 0);
        }
        Map<String, int[]> byProvince = new TreeMap<>();
        Map<String, int[]> byUploader = new TreeMap<>();
        for (Item i : all) {
            add(byProvince, i.province(), i.right());
            add(byUploader, i.uploader(), i.right());
        }
        List<int[]> groups = new ArrayList<>(byUploader.values());
        Random random = new Random(SEED);
        double[] shares = new double[DRAWS];
        for (int d = 0; d < DRAWS; d++) {
            int right = 0;
            int total = 0;
            for (int k = 0; k < groups.size(); k++) {
                int[] g = groups.get(random.nextInt(groups.size()));
                right += g[0];
                total += g[1];
            }
            shares[d] = (double) right / total;
        }
        Arrays.sort(shares);
        double average = byProvince.values().stream().mapToDouble(c -> (double) c[0] / c[1]).average().orElse(0);
        return new Score((int) all.stream().filter(Item::right).count(), all.size(), average,
                shares[(int) Math.round(0.025 * (DRAWS - 1))], shares[(int) Math.round(0.975 * (DRAWS - 1))],
                groups.size());
    }

    private static void add(Map<String, int[]> counts, String key, boolean right) {
        int[] c = counts.computeIfAbsent(key, k -> new int[2]);
        c[0] += right ? 1 : 0;
        c[1]++;
    }

    /** @return the score as one plain line; never null */
    public String line() {
        return String.format(Locale.ROOT, "%d of %d (%s); average over provinces %s; 95%% range %s to %s, "
                + "from resampling %d uploaders", right, total, total == 0 ? "-" : percent((double) right / total),
                percent(provinceAverage), percent(low), percent(high), uploaders);
    }

    private static String percent(double share) {
        return Math.round(100 * share) + "%";
    }
}
