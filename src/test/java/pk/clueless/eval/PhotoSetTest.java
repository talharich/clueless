package pk.clueless.eval;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.OptionalDouble;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import pk.clueless.dto.Photo;

/**
 * Tests for reading photos.csv and ground-truth.csv as fetch_photos.py writes them.
 *
 * Partitions: split (train, test, unknown) | limit (none, smaller, larger) | quoted fields | missing
 * column | missing file | ground truth (fine, bad number, each
 * precision, precision that does not fit the coordinates)
 */
class PhotoSetTest {

    @TempDir
    Path dir;

    private Path manifest() throws IOException {
        return Files.writeString(dir.resolve("photos.csv"), """
                id,file,source,licence,author,page_url,captured,split
                mapillary-2,mapillary/mapillary-2.jpg,mapillary,CC BY-SA 4.0,someone,https://m/2,2024-08-30,train
                wikimedia-7,wikimedia/wikimedia-7.jpg,wikimedia,CC BY 2.0,"Doe, Jane",https://c/File:A,,test
                mapillary-1,mapillary/mapillary-1.jpg,mapillary,CC BY-SA 4.0,other,https://m/1,2023-01-01,train
                """);
    }

    @Test
    void readsEveryRowSortedByIdWithFilesResolved() throws IOException {
        PhotoSet set = PhotoSet.load(manifest());
        assertEquals(List.of("mapillary-1", "mapillary-2", "wikimedia-7"), set.entries().stream().map(PhotoSet.Entry::id).toList());
        PhotoSet.Entry w = set.entries().get(2);
        assertEquals("Doe, Jane", w.author());
        assertEquals("", w.captured());
        assertEquals(dir.resolve("wikimedia/wikimedia-7.jpg"), w.file());
    }

    @Test
    void photosOfOneSplitAndALimit() throws IOException {
        PhotoSet set = PhotoSet.load(manifest());
        List<Photo> train = set.photos("train", Integer.MAX_VALUE);
        assertEquals(List.of("mapillary-1", "mapillary-2"), train.stream().map(Photo::id).toList());
        assertEquals(1, set.photos("train", 1).size());
        assertEquals(List.of("wikimedia-7"), set.photos("test", 10).stream().map(Photo::id).toList());
    }

    @Test
    void aLimitTakesAStableSpreadNotTheFirstIds() throws IOException {
        PhotoSet set = PhotoSet.load(manifest());
        List<String> first = set.photos("train", 1).stream().map(Photo::id).toList();
        assertEquals(first, set.photos("train", 1).stream().map(Photo::id).toList());
        assertEquals(List.copyOf(new java.util.TreeSet<>(first)), first);   // still sorted by id
        List<String> order = set.entries().stream().filter(e -> e.split().equals("train"))
                .sorted(java.util.Comparator.comparing(PhotoSet::spreadKey)).limit(1).map(PhotoSet.Entry::id).sorted().toList();
        assertEquals(order, first);
    }

    @Test
    void unknownSplitIsAnError() throws IOException {
        PhotoSet set = PhotoSet.load(manifest());
        assertThrows(IllegalArgumentException.class, () -> set.photos("holdout", 10));
    }

    @Test
    void onlyTrainAndTestAreSplits() throws IOException {
        assertEquals(List.of("train", "test", "sign-label"), PhotoSet.SPLITS);
        PhotoSet set = PhotoSet.load(manifest());
        assertThrows(IllegalArgumentException.class, () -> set.photos("validation", 10));
        assertThrows(IllegalArgumentException.class, () -> set.photos("all", 10)); // would mix test photos in
    }

    @Test
    void uploadersByPhotoIgnoringCaseAndSpacing() throws IOException {
        Files.writeString(dir.resolve("photos.csv"), """
                id,file,source,licence,author,page_url,captured,split
                m-1,a.jpg,mapillary,CC BY-SA 4.0,Road  Roid,https://m/1,,train
                m-2,b.jpg,mapillary,CC BY-SA 4.0, road roid ,https://m/2,,train
                m-3,c.jpg,mapillary,CC BY-SA 4.0,,https://m/3,,train
                """);
        assertEquals(Map.of("m-1", "road roid", "m-2", "road roid", "m-3", "m-3"),
                PhotoSet.load(dir.resolve("photos.csv")).uploaders()); // no name: a group of its own
    }

    @Test
    void missingColumnIsAnError() throws IOException {
        Path p = Files.writeString(dir.resolve("photos.csv"), "id,file\na,a.jpg\n");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> PhotoSet.load(p));
        assertTrue(e.getMessage().contains("split"), e.getMessage());
    }

    @Test
    void missingFileIsAnError() {
        assertThrows(IllegalArgumentException.class, () -> PhotoSet.load(dir.resolve("nope.csv")));
    }

    @Test
    void groundTruth() throws IOException {
        Path p = Files.writeString(dir.resolve("ground-truth.csv"), """
                id,lat,lon,province,district,point,sequence
                mapillary-1,31.5,74.3,Punjab,Lahore,Lahore|Muridke,S1
                wikimedia-7,33.7,73.05,Islamabad Capital Territory,Islamabad,"Islamabad|Old City",
                """);
        Map<String, GroundTruth> t = GroundTruth.load(p);
        assertEquals(new GroundTruth("mapillary-1", 31.5, 74.3, "Punjab", "Lahore"), t.get("mapillary-1"));
        assertEquals("Islamabad", t.get("wikimedia-7").district());
    }

    @Test
    void groundTruthPrecisionAndMissingCoordinates() throws IOException {
        Path p = Files.writeString(dir.resolve("ground-truth.csv"), """
                id,lat,lon,province,district,point,sequence,precision
                a,31.5,74.3,Punjab,Lahore,x,,gps
                b,,,Punjab,Lahore,x,,area
                c,,,Punjab,Lahore,x,,district
                d,31.5,74.3,Punjab,Lahore,x,,
                """);
        Map<String, GroundTruth> t = GroundTruth.load(p);
        assertEquals(GroundTruth.Precision.GPS, t.get("a").precision());
        assertEquals(new GroundTruth("b", OptionalDouble.empty(), OptionalDouble.empty(), "Punjab", "Lahore",
                GroundTruth.Precision.AREA), t.get("b"));
        assertEquals(GroundTruth.Precision.DISTRICT, t.get("c").precision());
        assertEquals(GroundTruth.Precision.GPS, t.get("d").precision()); // written before the column existed
    }

    @Test
    void groundTruthPrecisionMustFitTheCoordinates() throws IOException {
        for (String row : List.of("a,,,P,D,x,,gps", "a,31.5,,P,D,x,,area", "a,31.5,74.3,P,D,x,,area", "a,,,P,D,x,,near")) {
            Path p = Files.writeString(dir.resolve("ground-truth.csv"),
                    "id,lat,lon,province,district,point,sequence,precision\n" + row + "\n");
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GroundTruth.load(p), row);
            assertTrue(e.getMessage().contains("line 2"), e.getMessage());
        }
    }

    @Test
    void groundTruthWithABadNumberIsAnError() throws IOException {
        Path p = Files.writeString(dir.resolve("ground-truth.csv"), "id,lat,lon,province,district\na,north,74,P,D\n");
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> GroundTruth.load(p));
        assertTrue(e.getMessage().contains("line 2"), e.getMessage());
    }
}
