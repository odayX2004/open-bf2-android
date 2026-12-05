package io.github.sami16kazah.openbf2;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.Set;

/**
 * JVM tests of TouchLayout (cases 1-15 of the touch layout spec, 7.3), run by tools/test_touch_layout.sh.
 * Plain Java with no JUnit: each case prints its name, a failed check prints why, and any failure makes the exit
 * status 1. TouchLayout compiles here without android.jar, which keeps it pure Java.
 */
public final class TouchLayoutTest {
    private interface Case {
        void run() throws Exception;
    }

    private static int checks, failures;
    private static String current;

    public static void main(String[] args) {
        run("1 header", TouchLayoutTest::header);
        run("2 valid records", TouchLayoutTest::validRecords);
        run("3 rejects and clamps", TouchLayoutTest::rejects);
        run("4 merging and the def rules", TouchLayoutTest::merging);
        run("5 round trip and canonical order", TouchLayoutTest::roundTrip);
        run("6 locales", TouchLayoutTest::locales);
        run("7 files", TouchLayoutTest::files);
        run("8 contexts and samples", TouchLayoutTest::contexts);
        run("9 chains", TouchLayoutTest::chains);
        run("10 resolve", TouchLayoutTest::resolve);
        run("11 edits", TouchLayoutTest::edits);
        run("12 editor decisions", TouchLayoutTest::decisions);
        run("13 pedals", TouchLayoutTest::pedals);
        run("14 helpers", TouchLayoutTest::helpers);
        run("15 identity sanity", TouchLayoutTest::identities);
        System.out.println(failures == 0 ? "all " + checks + " checks passed" : failures + " of " + checks + " checks FAILED");
        System.exit(failures == 0 ? 0 : 1);
    }

    private static void run(String name, Case c) {
        current = name;
        System.out.println(name);
        try {
            c.run();
        } catch (Throwable e) {
            failures++;
            System.out.println("  FAIL " + name + ": " + e);
            e.printStackTrace(System.out);
        }
    }

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) {
            failures++;
            System.out.println("  FAIL " + current + ": " + what);
        }
    }

    private static void eq(Object want, Object got, String what) {
        check(want == null ? got == null : want.equals(got), what + ": want <" + want + "> got <" + got + ">");
    }

    private static final String HEAD = "openbf2-touch-layout 1\n";

    /** A layout of these lines under the header. */
    private static TouchLayout p(String... lines) { return TouchLayout.parse(HEAD + String.join("\n", lines) + "\n"); }

    private static String text(String... lines) {
        StringBuilder b = new StringBuilder(HEAD);
        for (String l : lines) b.append(l).append('\n');
        return b.toString();
    }

    // 1
    private static void header() throws IOException {
        File dir = Files.createTempDirectory("touchlayout").toFile();
        TouchLayout m = TouchLayout.load(new File(dir, TouchLayout.FILE));
        check(m.isEmpty(), "missing file: empty");
        eq("none", m.note(), "missing file note");
        dir.delete();
        String[] bad = {"", "\n\n", "hello\n", "openbf2-touch-layout 0\n", "openbf2-touch-layout x\n",
                "openbf2-touch-layout\n", "openbf2-touch-layout 1 2\n", "openbf2-touch-layout -1\n",
                "# a comment first\nopenbf2-touch-layout 1\n", "OpenBF2-touch-layout 1\n", "openbf2-touch-layout 1.0\n"};
        for (String t : bad) {
            m = TouchLayout.parse(t + "set all fire size=120\n");
            check(m.isEmpty() && !m.newer(), "not understood is empty: " + t.trim());
            eq("not understood", m.note(), "note of " + t.trim());
        }
        m = TouchLayout.parse("openbf2-touch-layout 2\nset all fire size=120\n");
        check(m.isEmpty() && m.newer(), "version 2: empty and newer");
        eq("newer", m.note(), "version 2 note");
        m = TouchLayout.parse("\n  \n\topenbf2-touch-layout   1  \nset all fire size=120\n");
        check(!m.isEmpty() && m.skipped() == 0, "blank lines and spaces around the header");
        eq("ok", m.note(), "good note");
        m = TouchLayout.parse("\uFEFFopenbf2-touch-layout 1\nset all fire size=120\n");
        check(!m.isEmpty(), "a byte order mark is ignored");
        m = TouchLayout.parse(null);
        check(m.isEmpty() && m.note().startsWith("error"), "parse(null) does not throw: " + m.note());
    }

    // 2
    private static void validRecords() {
        String t = "openbf2-touch-layout 1\r\n\r\n# a comment\r\n   # an indented comment\r\n"
                + "copy tank fire#1 y=0.6200 x=0.1800\r\n"
                + "add all +map#1 x=0.6600 y=0.3000\r\n"
                + "set all fire size=110 x=0.8 y=0.6\r\n"
                + "set\ttank.driver\tfire#1\thide=1\r\n"
                + " \t set foot.cmdr cmdr   size=130 \r\n"
                + "set screen.cmdr h.rclick x=0.0650 y=0.8600 future=7\r\n"
                + "set menu m.esc size=90\r\n"
                + "opt tank.driver pedals=1";                   // no final newline
        TouchLayout m = TouchLayout.parse(t);
        eq(0, m.skipped(), "skipped");
        eq("ok", m.note(), "note");
        TouchLayout.Def d = m.def("fire#1");
        check(d != null && d.tier.equals("tank") && d.x == 0.18f && d.y == 0.62f && d.copy() && d.source().equals("fire"),
                "the copy");
        d = m.def("+map#1");
        check(d != null && d.tier.equals("all") && d.x == 0.66f && d.y == 0.3f && !d.copy() && d.action().equals("map"),
                "the added button");
        TouchLayout.Entry e = m.entry("all", "fire");
        check(e != null && e.x == 0.8f && e.y == 0.6f && e.size == 110 && e.hide == -1, "set all fire");
        e = m.entry("tank.driver", "fire#1");
        check(e != null && Float.isNaN(e.x) && e.size == 0 && e.hide == 1, "set tank.driver fire#1");
        check(m.entry("foot.cmdr", "cmdr") != null && m.entry("foot.cmdr", "cmdr").size == 130, "tabs and spaces");
        check(m.entry("screen.cmdr", "h.rclick") != null && m.entry("screen.cmdr", "h.rclick").x == 0.065f, "screen tier");
        check(m.entry("menu", "m.esc") != null && m.entry("menu", "m.esc").size == 90, "menu tier");
        eq(1, m.pedals(TouchLayout.chain("tank.driver"), 3), "opt");
        eq(text("add all +map#1 x=0.6600 y=0.3000",
                "copy tank fire#1 x=0.1800 y=0.6200",
                "set all fire x=0.8000 y=0.6000 size=110",
                "set foot.cmdr cmdr size=130",
                "set tank.driver fire#1 hide=1",
                "set screen.cmdr h.rclick x=0.0650 y=0.8600",
                "set menu m.esc size=90",
                "opt tank.driver pedals=1"), m.write(), "canonical text");
        eq("8 records: 2 places, 3 sizes, 1 hidden, 1 copies, 1 added, 1 pedal options", m.summary(), "summary");
        m = p("set all jump size=120 future=7");
        check(m.entry("all", "jump") != null && m.skipped() == 0, "an unknown key is ignored");
        m = p("set all jump future=7");
        check(m.isEmpty() && m.skipped() == 1, "only unknown keys: skipped");
        m = p("copy screen h.rclick#2 x=0.1 y=0.2", "copy menu m.esc#1 x=0.1 y=0.2", "copy all gas#3 x=0.5 y=0.5",
                "add tank.gunner.3 +slot8#1 x=0.5 y=0.5", "add foot.leader +seat1#99 x=0.5 y=0.5");
        eq(0, m.skipped(), "copies in every domain, slots and seats");
        eq(5, m.allDefs().size(), "five defs");
    }

    // 3
    private static void rejects() {
        String[] lines = {
                "set tank.soldier fire size=120", "set foot.driver fire size=120", "set gun.driver fire size=120",
                "set tank.gunner.0 fire size=120", "set tank.gunner.17 fire size=120", "set screen.map h.esc size=120",
                "set Tank fire size=120", "set tank.driver.2 fire size=120", "set aa.gunner.02 fire size=120",
                "set all.foot fire size=120", "set screen. h.esc size=120", "set foot. fire size=120",
                "copy all fire#0 x=0.1 y=0.1", "copy all fire#100 x=0.1 y=0.1", "copy screen h.up#1 x=0.1 y=0.1",
                "add all +fly#1 x=0.1 y=0.1", "copy all fire#01 x=0.1 y=0.1", "copy all fire x=0.1 y=0.1",
                "add all map#1 x=0.1 y=0.1", "add all +slot9#1 x=0.1 y=0.1", "add all +seat0#1 x=0.1 y=0.1",
                "set all h.esc size=120", "set screen fire size=120", "add screen +map#1 x=0.1 y=0.1",
                "copy all h.esc#1 x=0.1 y=0.1", "copy screen fire#1 x=0.1 y=0.1", "set menu h.keys size=120",
                "set all fire x=NaN y=0.5", "set all fire x=Infinity y=0.5", "set all fire x=0x1p-2 y=0.5",
                "set all fire x=0.5f y=0.5", "set all fire x=-0.1 y=0.5", "set all fire x=.5 y=0.5",
                "set all fire x=1234 y=0.5", "set all fire x=0.1234567 y=0.5", "set all fire x=1e1 y=0.5",
                "set all fire x=0.5", "set all fire y=0.5", "set all fire hide=2", "set all fire hide=yes",
                "set all fire size=abc", "set all fire size=1000", "set all fire size=-1", "opt all pedals=3",
                "opt all pedals=", "opt screen pedals=1", "opt menu pedals=0", "opt all", "move all fire x=0.5 y=0.5",
                "copy all fire#1", "copy all fire#1 x=0.5", "set all fire#1 size=120", "set all +map#1 size=120",
                "set all fire", "set all", "set", "set all fire size", "set all fire =3",
                "set all fire size=110 size=120", "set all zzz size=120", "set all null size=120",
        };
        for (String l : lines) {
            TouchLayout m = p(l);
            check(m.isEmpty() && m.skipped() == 1, "rejected and counted: " + l + " (skipped " + m.skipped() + ")");
        }
        TouchLayout m = p(lines);
        eq(lines.length, m.skipped(), "all of them together");
        check(m.isEmpty(), "nothing left");
        m = p("set all fire x=1.5 y=0.25 size=20", "set all jump size=999", "set all low size=0", "set all rmb x=0 y=1");
        TouchLayout.Entry e = m.entry("all", "fire");
        check(e.x == 1f && e.y == 0.25f && e.size == 50, "x=1.5 -> 1, size=20 -> 50");
        eq(200, m.entry("all", "jump").size, "size=999 -> 200");
        eq(50, m.entry("all", "low").size, "size=0 -> 50");
        check(m.entry("all", "rmb").x == 0f && m.entry("all", "rmb").y == 1f, "x=0 y=1");
        eq(0, m.skipped(), "clamped lines are kept");
        String[] valid = {"all", "menu", "screen", "screen.spawn", "screen.cmdr", "screen.other", "foot", "skydive",
                "canopy", "ladder", "dead", "tank", "apc", "aa", "jeep", "boat", "jet", "heli", "gun", "other",
                "foot.soldier", "dead.cmdr", "ladder.leader", "tank.driver", "other.passenger", "boat.gunner.1",
                "jet.gunner.16", "heli.passenger.8", "aa.gunner.10"};
        for (String t : valid) check(TouchLayout.validTier(t), "valid tier " + t);
        String[] invalid = {"", "All", "foot.driver", "tank.soldier", "gun.gunner.2", "gun.driver", "tank.driver.2",
                "tank.gunner.0", "tank.gunner.17", "tank.gunner.x", "tank.gunner.2.1", "screen.map", "screen.cmdr.x",
                "menu.x", "all.foot", ".tank", "tank.", "foot.soldier.2", "jeep.gunner.+2", null};
        for (String t : invalid) check(!TouchLayout.validTier(t), "invalid tier " + t);
    }

    // 4
    private static void merging() {
        TouchLayout m = p("set all fire x=0.1 y=0.2", "set all fire size=120", "set all fire hide=1", "set all fire x=0.3 y=0.4");
        TouchLayout.Entry e = m.entry("all", "fire");
        check(e.x == 0.3f && e.y == 0.4f && e.size == 120 && e.hide == 1, "set merges field by field");
        m = p("copy foot fire#1 x=0.1 y=0.1", "copy tank fire#1 x=0.2 y=0.3");
        check(m.def("fire#1").tier.equals("tank") && m.def("fire#1").x == 0.2f, "a later copy wins");
        eq(0, m.skipped(), "a replaced copy is not skipped");
        m = p("set foot fire#2 size=120", "set foot fire#2 hide=1", "set all +map#3 size=120");
        check(m.isEmpty(), "orphans are dropped");
        eq(3, m.skipped(), "each orphan line counts");
        m = p("copy foot fire#1 x=0.1 y=0.1", "set skydive fire#1 size=120", "set tank fire#1 size=120",
                "set foot.leader fire#1 size=130", "set all fire#1 size=140", "set foot fire#1 x=0.5 y=0.6 size=110");
        eq(3, m.skipped(), "sets above or beside the home are dropped and counted");
        check(m.entry("skydive", "fire#1") == null && m.entry("tank", "fire#1") == null && m.entry("all", "fire#1") == null,
                "dropped sets are gone");
        check(m.entry("foot.leader", "fire#1") != null && m.entry("foot.leader", "fire#1").size == 130, "a set below the home is kept");
        TouchLayout.Def d = m.def("fire#1");
        check(d.x == 0.5f && d.y == 0.6f, "a place at the home moves the def");
        e = m.entry("foot", "fire#1");
        check(e != null && Float.isNaN(e.x) && e.size == 110, "the home entry keeps its size, not the place");
        m = p("copy foot fire#1 x=0.1 y=0.1", "set foot fire#1 x=0.5 y=0.6");
        check(m.entry("foot", "fire#1") == null && m.def("fire#1").x == 0.5f, "a home entry with only a place goes");
        m = p("add all +map#1 x=0.1 y=0.1", "set tank.gunner.2 +map#1 hide=1", "set screen +map#1 hide=1");
        check(m.entry("tank.gunner.2", "+map#1") != null, "all is the home of every play tier");
        eq(1, m.skipped(), "a screen tier is not below all");
        m = p("copy screen h.rclick#1 x=0.1 y=0.1", "set screen.cmdr h.rclick#1 size=150");
        check(m.entry("screen.cmdr", "h.rclick#1") != null && m.skipped() == 0, "screen.* is below screen");
        List<String> l = new ArrayList<>();
        for (int i = 1; i <= 9; i++) l.add("copy all fire#" + i + " x=0.1 y=0.1");
        l.add("set foot fire#9 size=120");
        l.add("set foot fire#8 size=120");
        m = p(l.toArray(new String[0]));
        check(m.def("fire#8") != null && m.def("fire#9") == null, "the ninth copy of a control is cut, in id order");
        check(m.entry("foot", "fire#9") == null && m.entry("foot", "fire#8") != null, "its sets go with it");
        eq(2, m.skipped(), "the cut def and its set count");
        l.clear();
        for (int i = 1; i <= 33; i++) l.add("add all +map#" + i + " x=0.1 y=0.1");
        l.add("set all +map#9 size=120");
        m = p(l.toArray(new String[0]));
        eq(TouchLayout.MAX_DEFS, m.allDefs().size(), "at most 32 defs");
        check(m.def("+map#9") == null && m.def("+map#33") != null, "the last in id order (+map#9) is cut");
        eq(2, m.skipped(), "the cut def and its set count");
    }

    // 5
    private static void roundTrip() {
        TouchLayout m = p("set menu m.esc size=110", "set screen.cmdr h.esc size=110", "set screen h.esc size=110",
                "set tank.gunner.2 fire size=110", "set tank fire size=110", "set all fire size=110",
                "set apc.driver fire size=110", "set aa fire size=110", "opt tank pedals=1", "opt all pedals=0",
                "copy tank.driver fire#2 x=0.1 y=0.2", "copy all fire#1 x=0.1 y=0.2", "copy screen h.esc#1 x=0.1 y=0.2",
                "add foot +map#1 x=0.1 y=0.2", "copy menu m.esc#1 x=0.1 y=0.2");
        eq(text("copy all fire#1 x=0.1000 y=0.2000",
                "add foot +map#1 x=0.1000 y=0.2000",
                "copy tank.driver fire#2 x=0.1000 y=0.2000",
                "copy screen h.esc#1 x=0.1000 y=0.2000",
                "copy menu m.esc#1 x=0.1000 y=0.2000",
                "set aa fire size=110",
                "set all fire size=110",
                "set tank fire size=110",
                "set apc.driver fire size=110",
                "set tank.gunner.2 fire size=110",
                "set screen h.esc size=110",
                "set screen.cmdr h.esc size=110",
                "set menu m.esc size=110",
                "opt all pedals=0",
                "opt tank pedals=1"), m.write(), "canonical order: domain, depth, name");
        String w = m.write();
        eq(w, TouchLayout.parse(w).write(), "write(parse(write(m)))");
        Random rnd = new Random(7);
        String[] keys = TouchLayout.contextKeys();
        List<String> tiers = new ArrayList<>();
        for (String k : keys) for (String t : TouchLayout.chain(k)) if (!tiers.contains(t)) tiers.add(t);
        tiers.add("screen");
        int stable = 0;
        for (int round = 0; round < 500; round++) {
            List<String> lines = new ArrayList<>();
            for (int n = rnd.nextInt(40); n > 0; n--) {
                String tier = tiers.get(rnd.nextInt(tiers.size()));
                String dom = TouchLayout.domain(tier);
                List<String> ids = new ArrayList<>();
                for (String[] c : TouchLayout.CONTROLS) if (c[1].equals(dom)) ids.add(c[0]);
                String id = ids.get(rnd.nextInt(ids.size()));
                float x = rnd.nextFloat() * 1.2f, y = rnd.nextFloat();
                switch (rnd.nextInt(5)) {
                    case 0:
                        if (!TouchLayout.NOT_COPYABLE.contains(id))
                            lines.add(String.format(Locale.ROOT, "copy %s %s#%d x=%.6f y=%.6f", tier, id, 1 + rnd.nextInt(12), x, y));
                        break;
                    case 1:
                        if (dom.equals(TouchLayout.PLAY))
                            lines.add(String.format(Locale.ROOT, "add %s +%s#%d x=%.5f y=%.3f", tier,
                                    TouchLayout.CELL_NAMES[1 + rnd.nextInt(23)], 1 + rnd.nextInt(5), x, y));
                        break;
                    case 2:
                        lines.add("opt " + tier + " pedals=" + rnd.nextInt(2));
                        break;
                    default:
                        StringBuilder b = new StringBuilder("set " + tier + " " + (rnd.nextInt(4) == 0 ? id + "#" + (1 + rnd.nextInt(3)) : id));
                        if (rnd.nextBoolean()) b.append(String.format(Locale.ROOT, " x=%.4f y=%.2f", x, y));
                        if (rnd.nextBoolean()) b.append(" size=").append(rnd.nextInt(260));
                        if (rnd.nextBoolean()) b.append(" hide=").append(rnd.nextInt(2));
                        lines.add(b.toString());
                        break;
                }
            }
            TouchLayout a = p(lines.toArray(new String[0]));
            String wa = a.write();
            TouchLayout b = TouchLayout.parse(wa);
            if (wa.equals(b.write()) && b.skipped() == 0) stable++;
            else System.out.println("  round " + round + " not stable:\n" + wa + "---\n" + b.write());
        }
        eq(500, stable, "500 random layouts round-trip with nothing skipped");
    }

    // 6
    private static void locales() {
        Locale saved = Locale.getDefault();
        try {
            for (String tag : new String[] {"ar", "fa", "hi-IN", "de-DE", "ar-EG", "th-TH-u-nu-thai"}) {
                Locale.setDefault(Locale.forLanguageTag(tag));
                TouchLayout m = new TouchLayout();
                m.setPlace("all", "fire", 0.8125f, 0.5f);
                m.setSize("all", "fire", 120);
                String w = m.write();
                check(w.contains("set all fire x=0.8125 y=0.5000 size=120\n"), tag + ": " + w.replace('\n', '|'));
                eq(w, TouchLayout.parse(w).write(), tag + ": round trip");
                check(m.summary().startsWith("1 records: 1 places"), tag + ": summary digits " + m.summary());
            }
        } finally {
            Locale.setDefault(saved);
        }
    }

    // 7
    private static void files() throws IOException {
        File dir = Files.createTempDirectory("touchlayout").toFile();
        File f = new File(dir, TouchLayout.FILE), tmp = new File(dir, TouchLayout.FILE + ".tmp");
        TouchLayout m = p("copy tank fire#1 x=0.18 y=0.62", "set all fire x=0.8 y=0.6 size=110", "opt tank pedals=1");
        m.save(f);
        check(f.isFile() && !tmp.exists(), "saved, no tmp left");
        TouchLayout back = TouchLayout.load(f);
        eq(m.write(), back.write(), "save then load");
        eq("ok", back.note(), "note after a save");
        write(tmp, "junk that is not a layout\n");
        eq(m.write(), TouchLayout.load(f).write(), "a stale .tmp is ignored");
        m.save(f);
        check(!tmp.exists(), "the stale .tmp is replaced by the save");
        new TouchLayout().save(f);
        check(!f.exists() && !tmp.exists(), "an empty model deletes the file");
        new TouchLayout().save(f);
        check(!f.exists(), "deleting a missing file is fine");
        File target = new File(dir, "target");
        check(target.mkdir() && new File(target, "child").createNewFile(), "a non-empty directory as the target");
        boolean threw = false;
        try {
            m.save(target);
        } catch (IOException e) {
            threw = true;
        }
        check(threw, "saving over a non-empty directory throws");
        check(!new File(dir, "target.tmp").exists(), "and removes the .tmp");
        threw = false;
        try {
            new TouchLayout().save(target);
        } catch (IOException e) {
            threw = true;
        }
        check(threw, "deleting a non-empty directory throws");
        TouchLayout d = TouchLayout.load(target);
        check(d.isEmpty() && d.note().startsWith("error"), "a directory reads as an error, not a throw: " + d.note());
        StringBuilder big = new StringBuilder(HEAD).append("set all fire size=120\n");
        while (big.length() < 65536 - 40) big.append("# padding padding padding padding padding\n");
        int cutLineStart = big.length();
        big.append("set all low size=140 # this line crosses the 64 KB cap and is dropped\n");
        check(cutLineStart < 65536 && big.length() > 65536, "the test line straddles the cap");
        while (big.length() < 70000) big.append("# padding padding padding padding padding\n");
        big.append("set all jump size=130\n");
        write(f, big.toString());
        check(f.length() >= 70000, "a 70,000 byte file");
        m = TouchLayout.load(f);
        check(m.entry("all", "fire") != null, "lines inside 64 KB are read");
        check(m.entry("all", "low") == null && m.entry("all", "jump") == null, "lines beyond 64 KB are not");
        eq(TouchLayout.parse(big.substring(0, cutLineStart)).write(), m.write(), "exactly the whole lines inside the cap");
        eq(1, m.skipped(), "the cut counts as one skipped line");
        write(f, "openbf2-touch-layout 1\nset all fire size=120\n");
        eq(0, TouchLayout.load(f).skipped(), "a short file is not cut");
        for (File x : new File[] {new File(target, "child"), target, f, tmp}) x.delete();
        dir.delete();
    }

    private static void write(File f, String s) throws IOException {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(s.getBytes(StandardCharsets.UTF_8));
        }
    }

    // 8
    private static final int[] ROLES = {0, 1 << 13, 1 << 12 | 1 << 13, 1 << 11};

    private static void contexts() {
        String[] keys = TouchLayout.contextKeys();
        eq(140, keys.length, "140 context keys");
        eq(140, new HashSet<>(Arrays.asList(keys)).size(), "all different");
        for (String k : keys) check(TouchLayout.validTier(k), "valid key " + k);
        for (String k : keys) {
            for (int roles : ROLES) {
                TouchLayout.Sample s = TouchLayout.sample(k, roles);
                eq(k, s.key, "sample key");
                int sit = 0;
                if (s.mode == TouchLayout.MODE_PLAY) {
                    sit = TouchLayout.situation(s.pw, s.cw, s.map);
                    eq(s.sit, sit, "situation of " + k + " roles " + roles);
                } else {
                    eq(0, s.sit, "no situation on screens and menus: " + k);
                }
                eq(k, TouchLayout.contextKey(TouchLayout.contextCode(s.mode, s.hud, sit, s.pw, s.cw)), "key of the sample " + k
                        + " roles " + roles);
                boolean vehicle = s.mode == TouchLayout.MODE_PLAY && (s.pw & 7) == 3;
                if (!vehicle) eq(4, (s.pw >>> 24) & 7, "category 4 without a vehicle: " + k);
            }
        }
        int pwFoot = 2 | 1 << 3 | 4 << 24;
        eq("foot.cmdr", key(TouchLayout.MODE_PLAY, -1, TouchLayout.FOOT, pwFoot, 1 << 11 | 1 << 12), "bits 11+12: commander");
        eq("foot.leader", key(TouchLayout.MODE_PLAY, -1, TouchLayout.FOOT, pwFoot, 1 << 12), "bit 12: squad leader");
        eq("foot.soldier", key(TouchLayout.MODE_PLAY, -1, TouchLayout.FOOT, pwFoot, 0), "no bits: soldier");
        eq("dead.soldier", key(TouchLayout.MODE_PLAY, -1, TouchLayout.DEAD, 1 | 4 << 24, 1 << 13), "dead");
        String[] byType = {"tank", "apc", "heli", "jeep", "jet", "aa", "boat"};
        for (int t = 0; t <= 6; t++) eq(byType[t], TouchLayout.CLASSES[TouchLayout.vehicleClass(0, t << 16)], "HUD type " + t);
        String[] byCat = {null, "boat", "jet", "heli"};
        for (int c = 1; c <= 3; c++) eq(byCat[c], TouchLayout.CLASSES[TouchLayout.vehicleClass(c << 24 | 3 << 20, 15 << 16)], "category " + c);
        eq("gun", TouchLayout.CLASSES[TouchLayout.vehicleClass(1 << 20, 15 << 16)], "type 15, one seat");
        eq("other", TouchLayout.CLASSES[TouchLayout.vehicleClass(3 << 20, 15 << 16)], "type 15, three seats");
        eq("gun", TouchLayout.CLASSES[TouchLayout.vehicleClass(0, 15 << 16)], "type 15, no seats");
        int tankGunner = 3 | 1 << 3 | 1 << 9 | 2 << 16 | 3 << 20;
        eq("tank.gunner.3", key(TouchLayout.MODE_PLAY, -1, TouchLayout.GUNNER, tankGunner, 0), "gunner seat 3 (pcoId 2)");
        eq("gun", key(TouchLayout.MODE_PLAY, -1, TouchLayout.GUNNER, 3 | 1 << 3 | 1 << 7 | 1 << 20, 15 << 16), "an emplacement");
        eq("jet.driver", key(TouchLayout.MODE_PLAY, -1, TouchLayout.JET, 3 | 1 << 3 | 1 << 7 | 2 << 20 | 2 << 24, 4 << 16), "a pilot");
        String[] group = new String[32];
        Arrays.fill(group, "screen.other");
        for (int h : new int[] {1, 13, 14, 17, 18, 19, 20, 26}) group[h] = "screen.spawn";
        for (int h : new int[] {15, 16, 21, 22, 23, 24, 25}) group[h] = "screen.cmdr";
        for (int h = 0; h < 32; h++) eq(group[h], key(TouchLayout.MODE_HUD, h, 0, 0, 0), "HUD mode " + h);
        eq("screen.spawn", key(TouchLayout.MODE_HUD, 13, 0, 0, 0), "13 is the squad name entry");
        eq("all", key(TouchLayout.MODE_PLAY, -1, 0, 0, 0), "sit 0");
        eq("menu", key(TouchLayout.MODE_MENU, -1, 0, 0, 0), "menu");
        eq("all", TouchLayout.contextKey(-1), "a code with no context");
        String[][] labels = {{"all", "ALL"}, {"foot", "ON FOOT"}, {"skydive", "SKYDIVING"}, {"canopy", "PARACHUTE"},
                {"ladder", "LADDER"}, {"dead", "DEAD"}, {"tank", "TANK"}, {"apc", "APC"}, {"aa", "ANTI-AIR"},
                {"jeep", "JEEP / CAR"}, {"boat", "BOAT"}, {"jet", "JET"}, {"heli", "HELICOPTER"}, {"gun", "EMPLACEMENT"},
                {"other", "OTHER VEHICLE"}, {"foot.soldier", "SOLDIER"}, {"canopy.leader", "SQUAD LEADER"},
                {"dead.cmdr", "COMMANDER"}, {"tank.driver", "DRIVER"}, {"jet.driver", "PILOT"}, {"heli.driver", "PILOT"},
                {"boat.gunner", "GUNNER"}, {"jeep.passenger", "PASSENGER"}, {"tank.gunner.3", "SEAT 3"},
                {"heli.passenger.16", "SEAT 16"}, {"screen", "ALL SCREENS"}, {"screen.spawn", "SPAWN / SQUAD"},
                {"screen.cmdr", "COMMANDER SCREEN"}, {"screen.other", "OTHER SCREENS"}, {"menu", "MENUS"}};
        for (String[] l : labels) eq(l[1], TouchLayout.tierLabel(l[0]), "label of " + l[0]);
        // the situation moved verbatim from FpsPad (3c33a90): the same answer for every combination of the bits it reads
        int[] bits = {3, 4, 5, 7, 8, 9, 10, 11};
        int compared = 0;
        for (int kind = 0; kind < 8; kind++) {
            for (int b = 0; b < 1 << bits.length; b++) {
                int pw = kind;
                for (int i = 0; i < bits.length; i++) if ((b >> i & 1) != 0) pw |= 1 << bits[i];
                for (int seats : new int[] {0, 1, 2, 6}) {
                    for (int cat = 0; cat < 5; cat++) {
                        for (int vtype : new int[] {0, 1, 2, 3, 4, 5, 6, 15}) {
                            for (int map = 0; map <= 4; map++) {
                                int p = pw | seats << 20 | cat << 24, c = vtype << 16;
                                if (oldSituation(p, c, map) != TouchLayout.situation(p, c, map)) {
                                    check(false, "situation differs for pw " + Integer.toHexString(p) + " cw " + Integer.toHexString(c) + " map " + map);
                                }
                                compared++;
                            }
                        }
                    }
                }
            }
        }
        check(compared == 8 * 256 * 4 * 5 * 8 * 5, "compared " + compared + " word combinations with the old situation()");
        eq(40, TouchLayout.CONTROLS.length, "40 built-in ids");
        int menu = 0, screen = 0, play = 0;
        Set<String> ids = new HashSet<>();
        for (String[] c : TouchLayout.CONTROLS) {
            ids.add(c[0]);
            if (c[1].equals(TouchLayout.MENU)) menu++;
            else if (c[1].equals(TouchLayout.SCREEN)) screen++;
            else if (c[1].equals(TouchLayout.PLAY)) play++;
            check(!c[2].isEmpty(), "caption of " + c[0]);
        }
        check(ids.size() == 40 && menu == 2 && screen == 13 && play == 25, "domains: menu 2, screen 13, play 25");
        eq(24, TouchLayout.CELL_NAMES.length, "CELL_NAMES 0..23");
        for (int cl = 1; cl < 48; cl++) {
            String a = TouchLayout.cellName(cl);
            if (a == null) {
                check((cl >= 24 && cl <= 30) || cl == 39, "a gap at " + cl);
                continue;
            }
            eq(cl, TouchLayout.cellId(a), "cellId(cellName(" + cl + "))");
            check(!TouchLayout.actionLabel(a).isEmpty(), "label of " + a);
        }
        eq(31, TouchLayout.cellId("slot1"), "slot1");
        eq(47, TouchLayout.cellId("seat8"), "seat8");
        eq(0, TouchLayout.cellId("slot9"), "slot9");
        eq(0, TouchLayout.cellId("seat0"), "seat0");
        eq(0, TouchLayout.cellId(""), "empty action");
        eq(0, TouchLayout.cellId("fly"), "unknown action");
        eq("SEAT 1", TouchLayout.actionLabel("seat1"), "seat1 label");
        eq("SLOT 8", TouchLayout.actionLabel("slot8"), "slot8 label");
        eq("EDIT HUD", TouchLayout.actionLabel("edit"), "edit label");
        eq("RELOAD (SEAT)", TouchLayout.actionLabel("reload"), "reload label");
        String dot = " " + (char) 0xB7 + " ";
        String[][] captions = {{"fire", "FIRE" + dot + "CHUTE skydiving" + dot + "SPAWN when dead"},
                {"rmb", "AIM" + dot + "ALT" + dot + "THROW" + dot + "MG" + dot + "TOW" + dot + "MISSILE" + dot + "GUIDED" + dot
                        + "CAMERA" + dot + "MSL/BMB"},
                {"jump", "JUMP" + dot + "LET GO on ladders" + dot + "WPN in vehicles"},
                {"reload", "RELOAD" + dot + "SMOKE in tanks" + dot + "FLARES or SMOKE for gunners"},
                {"low", "CROUCH / PRONE" + dot + "DUCK for gunners" + dot + "LOOK for pilots"},
                {"exit", "EXIT" + dot + "EJECT"}, {"seat", "SEAT: tap the next free seat, hold to pick"},
                {"cam", "PICKUP on foot" + dot + "CAM in vehicles"}, {"spot", "SPOT: commo rose"},
                {"enter", "ENTER a vehicle in reach"},
                {"upper", "WPN on foot (fan)" + dot + "left ALT for gunners" + dot + "FLARES for pilots"},
                {"left", "left FIRE for gunners and passengers" + dot + "CHUTE skydiving"},
                {"tag", "lock tag RUN" + dot + "CRUISE" + dot + "THR (tap to unlock)"},
                {"yes", "YES (questions)"}, {"no", "NO (questions)"}, {"more", "MORE: the drawer, holds EDIT HUD"},
                {"orders", "ORDERS: squad leaders and the commander"}, {"cmdr", "CMDR: the commander screen"},
                {"talk", "TALK: voice to the squad"}, {"leaders", "LEADERS: voice to the leaders"},
                {"gas", "GAS (pedals)"}, {"brake", "BRAKE: brake, then reverse (pedals)"},
                {"thrup", "THR+ in jets" + dot + "UP in helicopters (pedals)"},
                {"thrdown", "THR- in jets" + dot + "DOWN in helicopters (pedals)"}, {"boost", "AB: afterburner (jet pedals)"},
                {"h.rclick", "R-CLICK: the next tap right-clicks"}, {"h.up", "ARROW PAD: moves a zoomed map"},
                {"h.down", "ARROW PAD: moves a zoomed map"}, {"h.keys", "KEYS (the keyboard)"},
                {"m.keys", "KEYS (the keyboard)"}, {"m.esc", "ESC"}, {"h.zoom", "ZOOM"}, {"h.talk", "TALK"}};
        for (String[] c : captions) eq(c[1], TouchLayout.caption(c[0]), "caption of " + c[0]);
        eq(TouchLayout.caption("fire"), TouchLayout.caption("fire#3"), "a copy's caption is its control's");
        eq("MAP", TouchLayout.caption("+map#1"), "an added button's caption is its action");
    }

    private static String key(int mode, int hud, int sit, int pw, int cw) {
        return TouchLayout.contextKey(TouchLayout.contextCode(mode, hud, sit, pw, cw));
    }

    /** FpsPad's situation() at 3c33a90, verbatim (air() inlined as it was evaluated). */
    private static int oldSituation(int pw, int cw, int controlMap) {
        int kind = pw & 7;
        if (kind == 2 && bit(pw, 3) && bit(pw, 5)) return 4;
        if (kind <= 1 || kind > 5 || !bit(pw, 3) || bit(pw, 4)) return 7;
        if (kind == 2) return 3;
        if (kind == 4) return 5;
        if (kind == 5) return 6;
        if (bit(pw, 8) || controlMap == 0) return 11;
        if (controlMap == 2) return 12;
        if (controlMap == 3) return 13;
        boolean driver = bit(pw, 7);
        if (controlMap == 4) return driver ? 14 : 10;
        int seatCount = (pw >>> 20) & 15, vtype = (cw >>> 16) & 15;
        if (!driver || air(pw) || (seatCount <= 1 && vtype == 15)) return 10;
        boolean gun = bit(pw, 9) && vtype != 3 && (bit(pw, 10) || bit(pw, 11) || vtype == 0 || vtype == 1 || vtype == 5);
        return gun ? 8 : 9;
    }

    private static boolean air(int pw) { int cat = (pw >>> 24) & 7; return cat == 2 || cat == 3; }

    private static boolean bit(int word, int n) { return (word >>> n & 1) != 0; }

    // 9
    private static void chains() {
        String[][] cases = {{"tank.gunner.2", "all", "tank", "tank.gunner", "tank.gunner.2"},
                {"foot.leader", "all", "foot", "foot.leader"}, {"gun", "all", "gun"}, {"all", "all"},
                {"jet.driver", "all", "jet", "jet.driver"}, {"screen.cmdr", "screen", "screen.cmdr"}, {"screen", "screen"},
                {"menu", "menu"}};
        for (String[] c : cases) eq(Arrays.asList(c).subList(1, c.length), Arrays.asList(TouchLayout.chain(c[0])), "chain of " + c[0]);
        for (String k : TouchLayout.contextKeys()) {
            String[] ch = TouchLayout.chain(k);
            eq(k, ch[ch.length - 1], "a chain ends at its key");
            for (String t : ch) check(TouchLayout.validTier(t), "chain tier " + t + " of " + k);
        }
        eq(TouchLayout.PLAY, TouchLayout.domain("tank.gunner.2"), "play domain");
        eq(TouchLayout.SCREEN, TouchLayout.domain("screen.spawn"), "screen domain");
        eq(TouchLayout.MENU, TouchLayout.domain("menu"), "menu domain");
    }

    // 10
    private static void resolve() {
        TouchLayout m = p("copy foot fire#1 x=0.2000 y=0.6000", "add all +map#1 x=0.6600 y=0.3000",
                "set all fire x=0.5000 y=0.5000 size=120", "set foot fire size=130", "set foot.leader fire hide=1",
                "set all jump hide=1", "set foot jump hide=0", "set all more hide=1", "set foot.leader more size=150",
                "set foot.leader fire#1 x=0.3000 y=0.7000", "set foot.leader +map#1 hide=1", "set all fire#1 size=150",
                "opt all pedals=0", "opt tank pedals=1", "opt tank.driver pedals=0", "set screen h.esc size=80");
        eq(1, m.skipped(), "the set above the copy's home is dropped");
        String[] leader = TouchLayout.chain("foot.leader");
        TouchLayout.Look l = m.resolve(leader, leader.length, "fire");
        check(l.exists && l.hasPlace && l.x == 0.5f && l.y == 0.5f && "all".equals(l.placeTier), "place from all");
        check(l.size == 130 && "foot".equals(l.sizeTier), "size from foot");
        check(l.hide && "foot.leader".equals(l.hideTier), "hidden at foot.leader");
        l = m.resolve(leader, 1, "fire");
        check(l.size == 120 && !l.hide && l.hideTier == null && "all".equals(l.sizeTier), "cut at n=1");
        l = m.resolve(leader, 2, "fire");
        check(l.size == 130 && !l.hide, "cut at n=2");
        String[] soldier = TouchLayout.chain("foot.soldier");
        l = m.resolve(soldier, soldier.length, "jump");
        check(!l.hide && "foot".equals(l.hideTier), "hide=0 below a hide=1");
        String[] tank = TouchLayout.chain("tank.driver");
        l = m.resolve(tank, tank.length, "jump");
        check(l.hide && "all".equals(l.hideTier), "hidden from all elsewhere");
        l = m.resolve(leader, leader.length, "more");
        check(!l.hide && l.hideTier == null && l.size == 150, "UNHIDEABLE ignores hide, not size");
        l = m.resolve(leader, leader.length, "low");
        check(l.exists && !l.hasPlace && l.size == 100 && !l.hide && l.placeTier == null, "nothing set: the default");
        l = m.resolve(tank, tank.length, "fire#1");
        check(!l.exists, "a copy homed at foot does not exist in a tank");
        l = m.resolve(soldier, 1, "fire#1");
        check(!l.exists, "nor at all");
        l = m.resolve(soldier, 2, "fire#1");
        check(l.exists && l.hasPlace && l.x == 0.2f && l.y == 0.6f && "foot".equals(l.placeTier) && l.size == 100,
                "it exists from its home: its base place");
        l = m.resolve(leader, 3, "fire#1");
        check(l.x == 0.3f && l.y == 0.7f && "foot.leader".equals(l.placeTier), "a deeper set of the copy applies");
        l = m.resolve(tank, tank.length, "+map#1");
        check(l.exists && l.x == 0.66f && !l.hide && "all".equals(l.placeTier), "an added button homed at all");
        l = m.resolve(leader, leader.length, "+map#1");
        check(l.exists && l.hide && "foot.leader".equals(l.hideTier), "hidden deeper");
        l = m.resolve(TouchLayout.chain("screen.cmdr"), 2, "+map#1");
        check(!l.exists, "an added button does not exist on screens");
        eq(0, m.pedals(tank, 3), "the driver's option");
        eq(1, m.pedals(tank, 2), "the class's option");
        eq(0, m.pedals(tank, 1), "all's option");
        eq(0, m.pedals(TouchLayout.chain("jet.driver"), 3), "inherited from all");
        eq(-1, p("set all fire size=120").pedals(tank, 3), "no option: -1");
        eq(-1, m.pedals(TouchLayout.chain("screen.cmdr"), 2), "no option on screens");
        check(m.setsAt("foot", "fire") && m.setsAt("foot", "fire#1") && !m.setsAt("tank", "fire"), "setsAt");
        check(m.setsDeeper(leader, 2, "fire") && !m.setsDeeper(leader, 3, "fire"), "setsDeeper");
        check(m.setsDeeper(leader, 1, "fire#1"), "a deeper home counts");
        check(m.touches("foot") && m.touches("tank") && m.touches("screen") && !m.touches("jeep") && !m.touches("menu"), "touches");
        List<String> order = new ArrayList<>();
        for (TouchLayout.Def d : m.allDefs()) order.add(d.id);
        eq(Arrays.asList("+map#1", "fire#1"), order, "allDefs in id order");
        eq(1, m.defs(soldier, 1).size(), "defs of all");
        eq(2, m.defs(soldier, 2).size(), "defs of all and foot");
        eq(0, m.defs(TouchLayout.chain("screen"), 1).size(), "no defs on screens");
    }

    // 11
    private static void edits() {
        TouchLayout m = new TouchLayout();
        eq("fire#1", m.addCopy("all", "fire", 0.1f, 0.2f), "first copy");
        eq("fire#2", m.addCopy("all", "fire", 0.1f, 0.2f), "second copy");
        m.delete("fire#1");
        eq("fire#1", m.addCopy("foot", "fire", 0.1f, 0.2f), "the lowest free n");
        eq("fire#3", m.addCopy("foot", "fire#2", 0.1f, 0.2f), "a copy of a copy copies its source");
        eq("h.rclick#1", m.addCopy("screen.cmdr", "h.rclick", 0.1f, 0.2f), "a screen copy");
        eq(null, m.addCopy("screen", "h.up", 0.1f, 0.2f), "arrows cannot be copied");
        eq(null, m.addCopy("screen", "fire", 0.1f, 0.2f), "another domain");
        eq(null, m.addCopy("all", "h.esc", 0.1f, 0.2f), "another domain (screen id)");
        eq(null, m.addCopy("all", "+map#1", 0.1f, 0.2f), "an added button is not copied");
        eq(null, m.addCopy("all", "nothing", 0.1f, 0.2f), "an unknown id");
        eq(null, m.addCopy("all", null, 0.1f, 0.2f), "no id");
        eq(null, m.addCopy("tank.soldier", "fire", 0.1f, 0.2f), "a bad tier");
        for (int i = 4; i <= 8; i++) eq("fire#" + i, m.addCopy("all", "fire", 0.1f, 0.2f), "copy " + i);
        eq(null, m.addCopy("all", "fire", 0.1f, 0.2f), "at most 8 copies of one control");
        eq("+map#1", m.addAction("foot", "map", 0.5f, 0.5f), "an added button");
        eq("+map#2", m.addAction("all", "map", 0.5f, 0.5f), "another");
        eq("+slot3#1", m.addAction("tank.gunner.3", "slot3", 0.5f, 0.5f), "a slot");
        eq("+seat8#1", m.addAction("all", "seat8", 0.5f, 0.5f), "a seat");
        eq(null, m.addAction("screen", "map", 0.5f, 0.5f), "play tiers only");
        eq(null, m.addAction("all", "fly", 0.5f, 0.5f), "an unknown action");
        while (m.allDefs().size() < TouchLayout.MAX_DEFS) check(m.addAction("all", "horn", 0.5f, 0.5f) != null, "filling");
        eq(null, m.addAction("all", "horn", 0.5f, 0.5f), "at most 32 defs");
        eq(null, m.addCopy("all", "jump", 0.5f, 0.5f), "no copy beyond 32 defs");
        m = new TouchLayout();
        String map = m.addAction("foot", "map", 0.5f, 0.5f);
        m.setPlace("foot", map, 0.7f, 0.8f);
        check(m.def(map).x == 0.7f && m.def(map).y == 0.8f && m.entry("foot", map) == null, "setPlace at the home moves the def");
        m.setPlace("foot.leader", map, 0.2f, 0.3f);
        check(m.entry("foot.leader", map) != null && m.entry("foot.leader", map).x == 0.2f, "setPlace below the home");
        m.setPlace("all", map, 0.2f, 0.3f);
        check(m.entry("all", map) == null, "setPlace above the home is ignored");
        m.setPlace("screen", "fire", 0.2f, 0.3f);
        check(m.entry("screen", "fire") == null, "setPlace of another domain is ignored");
        m.clearPlace("foot", map);
        check(m.def(map).x == 0.7f, "clearPlace at the home is a no-op");
        m.clearPlace("foot.leader", map);
        check(m.entry("foot.leader", map) == null, "clearPlace removes the emptied entry");
        m.setPlace("all", "fire", 0.123456f, 1.7f);
        TouchLayout.Entry e = m.entry("all", "fire");
        check(e.x == TouchLayout.round4(0.123456f) && e.x == 0.1235f && e.y == 1f, "stored floats go through round4");
        m.setSize("all", "fire", 120);
        eq(120, m.entry("all", "fire").size, "setSize");
        m.setSize("all", "fire", 20);
        eq(50, m.entry("all", "fire").size, "setSize clamps up");
        m.setSize("all", "fire", 300);
        eq(200, m.entry("all", "fire").size, "setSize clamps down");
        m.setSize("all", "fire", 0);
        eq(0, m.entry("all", "fire").size, "setSize 0 clears");
        m.setHide("all", "fire", 1);
        eq(1, m.entry("all", "fire").hide, "setHide 1");
        m.setHide("all", "fire", 2);
        eq(1, m.entry("all", "fire").hide, "setHide 2 is ignored");
        m.setHide("all", "fire", -1);
        eq(-1, m.entry("all", "fire").hide, "setHide -1 clears");
        m.clearPlace("all", "fire");
        check(m.entry("all", "fire") == null, "an entry that sets nothing is pruned");
        m.setHide("all", "more", 1);
        check(m.entry("all", "more") == null, "MORE cannot be hidden");
        m.setHide("menu", "m.keys", 1);
        m.setHide("screen", "h.keys", 1);
        check(m.entry("menu", "m.keys") == null && m.entry("screen", "h.keys") == null, "KEYS cannot be hidden");
        m.setHide("all", "more", 0);
        check(m.entry("all", "more") != null && m.entry("all", "more").hide == 0, "showing is allowed");
        m.resetControl("all", "more");
        check(m.entry("all", "more") == null, "resetControl");
        m.resetControl("foot", map);
        check(m.def(map) != null, "resetControl never removes a def");
        String fire1 = m.addCopy("foot", "fire", 0.1f, 0.1f);
        m.setPlace("foot.leader", fire1, 0.4f, 0.4f);
        m.setSize("foot.soldier", fire1, 120);
        m.setSize("foot", fire1, 140);
        m.delete(fire1);
        check(m.def(fire1) == null && m.entry("foot.leader", fire1) == null && m.entry("foot.soldier", fire1) == null
                && m.entry("foot", fire1) == null, "delete removes every entry of the id");
        fire1 = m.addCopy("foot", "fire", 0.1f, 0.1f);
        m.setPlace("foot.leader", fire1, 0.4f, 0.4f);
        m.setSize("foot", "jump", 120);
        m.setPedals("foot", 1);
        m.setSize("tank", "jump", 130);
        m.resetTier("foot");
        check(m.def(fire1) == null && m.entry("foot.leader", fire1) == null && m.def(map) == null, "resetTier deletes its defs");
        check(m.entry("foot", "jump") == null && m.pedals(TouchLayout.chain("foot.soldier"), 3) == -1, "and its entries and option");
        check(m.entry("tank", "jump") != null, "other tiers stay");
        m.setPedals("tank", 1);
        eq(1, m.pedals(TouchLayout.chain("tank.driver"), 3), "setPedals");
        m.setPedals("tank", 2);
        eq(1, m.pedals(TouchLayout.chain("tank.driver"), 3), "setPedals 2 is ignored");
        m.setPedals("screen", 1);
        eq(-1, m.pedals(TouchLayout.chain("screen.cmdr"), 2), "no pedal option on screens");
        m.setPedals("tank", -1);
        eq(-1, m.pedals(TouchLayout.chain("tank.driver"), 3), "setPedals -1 clears");
        m.addCopy("all", "fire", 0.3f, 0.3f);
        m.addAction("tank", "horn", 0.3f, 0.3f);
        m.setHide("jet.driver", "low", 1);
        m.setPedals("jet", 1);
        String w = m.write();
        eq(w, TouchLayout.parse(w).write(), "an edited layout round-trips");
        eq(0, TouchLayout.parse(w).skipped(), "and nothing in it is skipped");
        m.resetAll();
        check(m.isEmpty(), "resetAll");
        eq(HEAD, m.write(), "an empty layout is the header alone");
        m.setHide("all", "jump", 1);
        m.setHide("all", "jump", -1);
        check(m.isEmpty() && m.entry("all", "jump") == null, "empty entries are pruned");
    }

    // 12
    private static void decisions() {
        final int MOVED = TouchLayout.MOVED, SNAPPED = TouchLayout.SNAPPED, REFUSED = TouchLayout.REFUSED;
        float w = 2340, h = 1080, near = 0.0199f * h / w, far = 0.0201f * h / w;
        String[] foot = TouchLayout.chain("foot.soldier");               // all, foot, foot.soldier
        float fx = 0.82f, fy = 0.62f;                                     // FIRE's default centre
        // moveTo: a drop within 0.02 h of the inherited place snaps (T's place goes), beyond it sets T's place
        TouchLayout m = new TouchLayout();
        eq(SNAPPED, m.moveTo(foot, 1, "fire", fx + near, fy, fx, fy, w, h), "a drop 0.0199 h from home");
        check(m.isEmpty(), "a snap at the default sets nothing");
        eq(MOVED, m.moveTo(foot, 1, "fire", fx + far, fy, fx, fy, w, h), "a drop 0.0201 h from home");
        TouchLayout.Entry e = m.entry("foot", "fire");
        check(e != null && e.x == TouchLayout.round4(fx + far) && e.y == fy, "the place at T");
        eq(SNAPPED, m.moveTo(foot, 1, "fire", fx, fy + 0.0199f, fx, fy, w, h), "dropped back by its default");
        check(m.entry("foot", "fire") == null, "the snap cleared T's place");
        m.setPlace("all", "fire", 0.5f, 0.5f);
        eq(MOVED, m.moveTo(foot, 1, "fire", 0.6f, 0.6f, fx, fy, w, h), "moved below ALL's place");
        eq(SNAPPED, m.moveTo(foot, 1, "fire", 0.5f + near, 0.5f, fx, fy, w, h), "home is the place ALL gives");
        check(m.entry("foot", "fire") == null && m.entry("all", "fire") != null, "only T's place went");
        eq(MOVED, m.moveTo(foot, 1, "fire", fx, fy, fx, fy, w, h), "below ALL the default is not home");
        check(m.entry("foot", "fire") != null && m.entry("foot", "fire").x == fx, "the default set at T");
        String c = m.addCopy("foot", "fire", 0.2f, 0.6f);
        eq(TouchLayout.DEF_MOVED, m.moveTo(foot, 1, c, 0.2001f, 0.6f, 0.2f, 0.6f, w, h), "a copy at its home");
        check(m.def(c).x == 0.2001f && m.entry("foot", c) == null, "the def itself moved, with no snapping");
        eq(SNAPPED, m.moveTo(foot, 2, c, 0.2001f + near, 0.6f, 0f, 0f, w, h), "below its home, by its place");
        check(m.entry("foot.soldier", c) == null, "no place below the home");
        eq(MOVED, m.moveTo(foot, 2, c, 0.3f, 0.6f, 0f, 0f, w, h), "below its home, elsewhere");
        check(m.entry("foot.soldier", c) != null && m.entry("foot.soldier", c).x == 0.3f, "a place below the home");
        eq(REFUSED, m.moveTo(foot, 0, c, 0.3f, 0.3f, 0f, 0f, w, h), "above its home");
        eq(REFUSED, m.moveTo(foot, 3, "fire", 0.3f, 0.3f, fx, fy, w, h), "no such level");
        eq(REFUSED, m.moveTo(foot, 1, "h.esc", 0.3f, 0.3f, fx, fy, w, h), "a control of another domain");
        check(m.entry("all", c) == null && m.entry("foot", "h.esc") == null, "refusals change nothing");
        eq(m.write(), TouchLayout.parse(m.write()).write(), "moves round-trip");
        // sizeStep: the new size, cleared when it equals the inherited one, clamped to 50-200
        m = new TouchLayout();
        eq(110, m.sizeStep(foot, 1, "fire", 10), "+10");
        eq(110, m.entry("foot", "fire").size, "set at T");
        eq(100, m.sizeStep(foot, 1, "fire", -10), "-10");
        check(m.isEmpty(), "back to the inherited size: cleared");
        m.setSize("all", "fire", 120);
        eq(110, m.sizeStep(foot, 1, "fire", -10), "below ALL's 120");
        eq(110, m.entry("foot", "fire").size, "110 at T");
        eq(120, m.sizeStep(foot, 1, "fire", 10), "up to ALL's 120");
        check(m.entry("foot", "fire") == null, "ALL's size again: T's cleared");
        m.setSize("foot", "fire", 200);
        eq(200, m.sizeStep(foot, 1, "fire", 10), "clamped at 200");
        eq(200, m.entry("foot", "fire").size, "200 stays");
        m.setSize("foot", "fire", 50);
        eq(50, m.sizeStep(foot, 1, "fire", -10), "clamped at 50");
        eq(50, m.entry("foot", "fire").size, "50 stays");
        c = m.addCopy("foot", "jump", 0.3f, 0.3f);
        eq(110, m.sizeStep(foot, 1, c, 10), "a copy at its home");
        eq(100, m.sizeStep(foot, 1, c, -10), "and back: nothing above its home, so 100 is inherited");
        check(m.entry("foot", c) == null, "cleared");
        eq(100, m.sizeStep(foot, 0, c, 10), "above its home: refused");
        check(m.entry("all", c) == null, "nothing set above the home");
        // toggleHide: SHOW in two steps below a level that hides, MORE and KEYS refused
        m = new TouchLayout();
        m.setHide("foot", "jump", 1);
        eq(TouchLayout.SHOWN, m.toggleHide(foot, 1, "jump"), "SHOW where T hides it");
        check(m.isEmpty(), "one step: T's hiding went");
        eq(TouchLayout.HIDDEN, m.toggleHide(foot, 1, "jump"), "HIDE");
        eq(1, m.entry("foot", "jump").hide, "hidden at T");
        eq(TouchLayout.SHOWN, m.toggleHide(foot, 2, "jump"), "SHOW below the hiding level");
        eq(0, m.entry("foot.soldier", "jump").hide, "two steps: T shows it");
        check(!m.resolve(foot, 3, "jump").hide && m.resolve(foot, 2, "jump").hide, "shown at T, still hidden above");
        eq(TouchLayout.HIDDEN, m.toggleHide(foot, 2, "jump"), "HIDE again below");
        eq(1, m.entry("foot.soldier", "jump").hide, "hidden at T");
        eq(TouchLayout.SHOWN, m.toggleHide(foot, 2, "jump"), "and SHOW again");
        eq(0, m.entry("foot.soldier", "jump").hide, "shown at T again");
        eq(REFUSED, m.toggleHide(foot, 1, "more"), "MORE");
        check(m.entry("foot", "more") == null, "MORE is not hidden");
        eq(REFUSED, m.toggleHide(TouchLayout.chain("menu"), 0, "m.keys"), "KEYS in the menus");
        eq(REFUSED, m.toggleHide(TouchLayout.chain("screen.cmdr"), 1, "h.keys"), "KEYS on the screens");
        eq(REFUSED, m.toggleHide(foot, 1, "h.esc"), "another domain");
        eq(REFUSED, p("set all more hide=1").toggleHide(foot, 1, "more"), "a file's hide=1 on MORE changes nothing");
        // padMove: one delta for the four arrows; near the inherited centre the places at T go
        String[] spawn = TouchLayout.chain("screen.spawn");               // screen, screen.spawn
        String[] pad = TouchLayout.PAD_IDS;
        float[] dx = {0.885f, 0.835f, 0.935f, 0.885f}, dy = {0.66f, 0.76f, 0.76f, 0.86f};
        eq(Arrays.asList("h.up", "h.left", "h.right", "h.down"), Arrays.asList(pad), "PAD_IDS");
        m = new TouchLayout();
        eq(MOVED, m.padMove(spawn, 1, -0.1f, 0f, dx, dy, w, h), "the pad dragged left");
        for (int i = 0; i < 4; i++) {
            e = m.entry("screen.spawn", pad[i]);
            check(e != null && e.x == TouchLayout.round4(dx[i] - 0.1f) && e.y == dy[i], "moved: " + pad[i]);
        }
        eq(SNAPPED, m.padMove(spawn, 1, 0.1f - near, 0f, dx, dy, w, h), "dragged back near home");
        check(m.isEmpty(), "the four places at T are cleared");
        eq(MOVED, m.padMove(spawn, 1, 0.5f, 0f, dx, dy, w, h), "dragged far right");
        float cut = 1f - 0.935f;
        check(m.entry("screen.spawn", "h.right").x == 1f, "RIGHT stops at the edge");
        for (int i = 0; i < 4; i++) {
            check(m.entry("screen.spawn", pad[i]).x == TouchLayout.round4(dx[i] + cut), "the delta is cut, the shape kept: " + pad[i]);
        }
        m = new TouchLayout();
        eq(MOVED, m.padMove(spawn, 0, -0.2f, 0f, dx, dy, w, h), "moved for every screen");
        eq(SNAPPED, m.padMove(spawn, 1, near, 0f, dx, dy, w, h), "home below is the place SCREEN gives");
        check(m.entry("screen.spawn", "h.up") == null && m.entry("screen", "h.up") != null, "nothing at T");
        eq(REFUSED, m.padMove(foot, 1, 0.1f, 0f, dx, dy, w, h), "not a screen level");
        eq(REFUSED, m.padMove(spawn, 1, 0.1f, 0f, null, dy, w, h), "no defaults");
        // padSize: the offsets from the group centre scale by s / 100
        m = new TouchLayout();
        eq(110, m.padSize(spawn, 1, 10, dx, dy), "+10");
        float mx = (((0f + dx[0]) + dx[1]) + dx[2] + dx[3]) / 4f, my = (((0f + dy[0]) + dy[1]) + dy[2] + dy[3]) / 4f;
        for (int i = 0; i < 4; i++) {
            e = m.entry("screen.spawn", pad[i]);
            check(e != null && e.size == 110 && e.x == TouchLayout.round4(mx + (dx[i] - mx) * 110 / 100f)
                    && e.y == TouchLayout.round4(my + (dy[i] - my) * 110 / 100f), "spread by 110 %: " + pad[i]);
        }
        check(Math.abs(m.entry("screen.spawn", "h.up").y - 0.65f) < 1e-4f && Math.abs(m.entry("screen.spawn", "h.left").x - 0.83f) < 1e-4f
                && Math.abs(m.entry("screen.spawn", "h.right").x - 0.94f) < 1e-4f && Math.abs(m.entry("screen.spawn", "h.down").y - 0.87f) < 1e-4f,
                "around (0.885, 0.76)");
        eq(100, m.padSize(spawn, 1, -10, dx, dy), "-10");
        check(m.isEmpty(), "places and sizes equal to the inherited ones are cleared");
        m.padMove(spawn, 1, -0.2f, 0f, dx, dy, w, h);
        eq(120, m.padSize(spawn, 1, 20, dx, dy), "+20 after a move");
        check(Math.abs(m.entry("screen.spawn", "h.left").x - (0.685f - 0.06f)) < 1e-4f, "grown around the moved centre");
        eq(SNAPPED, m.padMove(spawn, 1, 0.2f, 0f, dx, dy, w, h), "dragged home with T's spread");
        check(m.entry("screen.spawn", "h.left") != null && Math.abs(m.entry("screen.spawn", "h.left").x - (0.885f - 0.06f)) < 1e-4f,
                "the spread stays, centred at home");
        eq(100, m.padSize(spawn, 1, -20, dx, dy), "-20");
        check(m.isEmpty(), "and nothing is left");
        eq(200, m.padSize(spawn, 1, 150, dx, dy), "clamped at 200");
        eq(200, m.padSize(spawn, 1, 10, dx, dy), "stays at 200");
        eq(m.write(), TouchLayout.parse(m.write()).write(), "pad edits round-trip");
        eq(100, new TouchLayout().padSize(foot, 1, 10, dx, dy), "not a screen level: refused");
        // copySpot: the mirror when it is free, freeSpot when not
        float r = 0.12f * h;
        float[] none = {};
        float[] s = TouchLayout.copySpot(fx, fy, r, none, none, none, w, h, null);
        check(s[0] == (1f - fx) * w && s[1] == fy * h, "the mirror when free: " + s[0] + "," + s[1]);
        float[] cx = {(1f - fx) * w}, cy = {fy * h}, reach = {50};
        s = TouchLayout.copySpot(fx, fy, r, cx, cy, reach, w, h, null);
        float[] f = TouchLayout.freeSpot(cx, cy, reach, r, w, h, null);
        check(s[0] == f[0] && s[1] == f[1], "an item at the mirror: freeSpot");
        s = TouchLayout.copySpot(0.97f, 0.5f, 0.1f * h, none, none, none, w, h, null);
        f = TouchLayout.freeSpot(none, none, none, 0.1f * h, w, h, null);
        check(s[0] == f[0] && s[1] == f[1], "a mirror whose circle leaves the screen: freeSpot");
        s = TouchLayout.copySpot(0.5f, 0.5f, r, new float[] {0.5f * w}, new float[] {0.5f * h}, new float[] {1.3f * r}, w, h, null);
        check(s[0] != 0.5f * w || s[1] != 0.5f * h, "the middle mirrors onto itself: freeSpot");
        float[] avoid = {0, 0.5f * h, 0.3f * w, h};
        s = TouchLayout.copySpot(fx, fy, r, none, none, none, w, h, avoid);
        f = TouchLayout.freeSpot(none, none, none, r, w, h, avoid);
        check(s[0] == f[0] && s[1] == f[1], "a mirror in the avoided rect: freeSpot");
        // toolbarTop: the side whose rect meets fewer item circles, ties to TOP
        float[] tr = TouchLayout.toolbarRect(true, w, h), br = TouchLayout.toolbarRect(false, w, h);
        check(tr[0] == 0.30f * w && tr[1] == 0.005f * h && tr[2] == 0.70f * w && tr[3] == 0.185f * h, "the TOP rect");
        check(br[0] == 0.30f * w && br[1] == 0.815f * h && br[2] == 0.70f * w && br[3] == 0.995f * h, "the BOTTOM rect");
        check(TouchLayout.toolbarTop(none, none, none, w, h) && TouchLayout.toolbarTop(null, null, null, w, h), "no items: TOP");
        float talk = 1.3f * 0.052f * h, reload = 1.3f * 0.07f * h, leaders = 1.3f * 0.052f * h;
        check(!TouchLayout.toolbarTop(new float[] {0.32f * w}, new float[] {0.085f * h}, new float[] {talk}, w, h),
                "TALK under TOP: BOTTOM");
        check(TouchLayout.toolbarTop(new float[] {0.715f * w}, new float[] {0.80f * h}, new float[] {reload}, w, h),
                "RELOAD under BOTTOM: TOP");
        check(TouchLayout.toolbarTop(new float[] {0.32f * w, 0.715f * w}, new float[] {0.085f * h, 0.80f * h},
                new float[] {talk, reload}, w, h), "one under each: a tie goes to TOP");
        check(!TouchLayout.toolbarTop(new float[] {0.32f * w, 0.405f * w, 0.715f * w}, new float[] {0.085f * h, 0.085f * h, 0.80f * h},
                new float[] {talk, leaders, reload}, w, h), "two under TOP, one under BOTTOM: BOTTOM");
        check(TouchLayout.toolbarTop(new float[] {0.235f * w}, new float[] {0.085f * h}, new float[] {1.3f * 0.058f * h}, w, h),
                "CMDR beside TOP: TOP");
    }

    // 13
    private static void pedals() {
        int W = TouchLayout.K_W, S = TouchLayout.K_S, SH = TouchLayout.K_SHIFT;
        // gas, brake, boost -> keys, by family (5.1): land and sea, jet, helicopter without altitude hold
        int[][] table = {
                // g b o  family 0  family 1  family 2
                {0, 0, 0, 0, 0, 0},
                {1, 0, 0, W, W, W},
                {0, 1, 0, S, S, S},
                {1, 1, 0, S, S, S},
                {0, 0, 1, 0, W | SH, 0},
                {1, 0, 1, W, W | SH, W},
                {0, 1, 1, S, S, S},
                {1, 1, 1, S, S, S}};
        for (int[] row : table) {
            for (int fam = 0; fam < 3; fam++) {
                eq(row[3 + fam], TouchLayout.pedalKeys(fam, row[0] == 1, row[1] == 1, row[2] == 1),
                        "family " + fam + " gas " + row[0] + " brake " + row[1] + " boost " + row[2]);
            }
        }
        eq(0f, TouchLayout.pedalClimb(false, false), "climb: none");
        eq(1f, TouchLayout.pedalClimb(true, false), "climb: UP");
        eq(-1f, TouchLayout.pedalClimb(false, true), "climb: DOWN");
        eq(-1f, TouchLayout.pedalClimb(true, true), "climb: DOWN wins");
        // where pedals can drive (drivers and pilots), and the launcher bit of each kind (5.4)
        int[] bits = new int[16];
        bits[TouchLayout.TANK] = bits[TouchLayout.CAR] = bits[TouchLayout.BOAT] = 1;
        bits[TouchLayout.JET] = 2;
        bits[TouchLayout.HELI] = 4;
        for (int s = -1; s < 16; s++) {
            int want = s >= 0 ? bits[s] : 0;
            eq(want, TouchLayout.pedalFamily(s), "pedalFamily(" + s + ")");
            eq(want != 0, TouchLayout.drivable(s), "drivable(" + s + ")");
        }
        check(!TouchLayout.drivable(TouchLayout.GUNNER) && !TouchLayout.drivable(TouchLayout.PASSENGER)
                && !TouchLayout.drivable(TouchLayout.FOOT), "gunners, passengers and soldiers never get pedals");
        // a launcher choice turns on exactly its kinds: (pedals & pedalFamily(sit)) != 0
        for (int choice = 0; choice < 8; choice++) {
            check(((choice & TouchLayout.pedalFamily(TouchLayout.TANK)) != 0) == ((choice & 1) != 0)
                    && ((choice & TouchLayout.pedalFamily(TouchLayout.JET)) != 0) == ((choice & 2) != 0)
                    && ((choice & TouchLayout.pedalFamily(TouchLayout.HELI)) != 0) == ((choice & 4) != 0)
                    && (choice & TouchLayout.pedalFamily(TouchLayout.GUNNER)) == 0, "launcher choice " + choice);
        }
    }

    // 14
    private static void helpers() {
        eq(0.1234f, TouchLayout.round4(0.12344f), "round4 down");
        eq(0.1235f, TouchLayout.round4(0.12346f), "round4 up");
        eq(0f, TouchLayout.round4(-0.5f), "round4 clamps to 0");
        eq(1f, TouchLayout.round4(1.5f), "round4 clamps to 1");
        eq(0f, TouchLayout.round4(Float.NaN), "round4 of NaN");
        int bad = 0;
        for (int k = 0; k <= 10000; k++) {
            float v = k / 10000f;
            String s = String.format(Locale.ROOT, "%.4f", v);
            if (TouchLayout.round4(v) != v || TouchLayout.round4(Float.parseFloat(s)) != v || Float.parseFloat(s) != v) bad++;
        }
        eq(0, bad, "every 4-digit value survives round4, %.4f and parseFloat");
        float w = 2340, h = 1080;
        check(TouchLayout.nearHome(0.5f, 0.5f + 0.0199f, 0.5f, 0.5f, w, h), "0.0199 h below: near");
        check(!TouchLayout.nearHome(0.5f, 0.5f + 0.0201f, 0.5f, 0.5f, w, h), "0.0201 h below: not near");
        check(TouchLayout.nearHome(0.5f + 0.0199f * h / w, 0.5f, 0.5f, 0.5f, w, h), "0.0199 h aside: near");
        check(!TouchLayout.nearHome(0.5f + 0.0201f * h / w, 0.5f, 0.5f, 0.5f, w, h), "0.0201 h aside: not near");
        float r = 0.06f * h;
        float[] none = {};
        float[] s = TouchLayout.freeSpot(none, none, none, r, w, h, null);
        check(s[0] == 0.50f * w && s[1] == 0.30f * h, "the first candidate: " + s[0] + "," + s[1]);
        s = TouchLayout.freeSpot(new float[] {0.5f * w}, new float[] {0.3f * h}, new float[] {50}, r, w, h, null);
        check(s[0] == 0.58f * w && s[1] == 0.30f * h, "then the next column: " + s[0] + "," + s[1]);
        s = TouchLayout.freeSpot(new float[] {0.5f * w, 0.58f * w}, new float[] {0.3f * h, 0.3f * h}, new float[] {50, 50}, r, w, h, null);
        check(s[0] == 0.42f * w && s[1] == 0.30f * h, "columns from the middle out: " + s[0] + "," + s[1]);
        s = TouchLayout.freeSpot(none, none, none, r, w, h, new float[] {0, 0, w, 0.35f * h});
        check(s[0] == 0.50f * w && s[1] == 0.45f * h, "the rect (a toolbar) is avoided: " + s[0] + "," + s[1]);
        float[] top = {0.30f * w, 0.005f * h, 0.70f * w, 0.185f * h};
        s = TouchLayout.freeSpot(none, none, none, r, w, h, top);
        check(s[0] == 0.50f * w && s[1] == 0.30f * h, "the TOP toolbar leaves the first row free");
        s = TouchLayout.freeSpot(none, none, none, 0.25f * h, w, h, null);
        check(s[0] == 0.50f * w && s[1] == 0.45f * h, "a circle that would leave the screen moves down a row");
        s = TouchLayout.freeSpot(new float[] {0.5f * w}, new float[] {0.5f * h}, new float[] {5000}, r, w, h, null);
        check(s[0] == 0.5f * w && s[1] == 0.5f * h, "nothing free: the middle");
        s = TouchLayout.freeSpot(null, null, null, r, w, h, null);
        check(s[0] == 0.50f * w && s[1] == 0.30f * h, "no items at all");
    }

    // 15
    private static void identities() {
        // FpsPad's petal x (PETAL_X), the WPN control's fx, the seat chips and the default radii
        float[] petalX = {0, 0.164f, 0.228f, 0.292f, 0.164f, 0.228f, 0.292f, 0.356f, 0.356f};
        float[] fr = {0.12f, 0.13f, 0.10f, 0.075f, 0.07f, 0.068f, 0.065f, 0.062f, 0.06f, 0.058f, 0.055f, 0.052f, 0.05f,
                0.048f, 0.045f};
        float fx = 0.09f, seatFx = 0.745f;
        Random rnd = new Random(15);
        int bad = 0;
        for (int i = 0; i < 10000; i++) {
            float w = 600 + rnd.nextFloat() * 3400, h = 360 + rnd.nextFloat() * 1800, scale = 0.8f + rnd.nextFloat() * 0.4f;
            for (int s = 1; s <= 8; s++) if (petalX[s] * w + (fx * w - fx * w) != petalX[s] * w) bad++;
            for (int c = 0; c < 8; c++) {
                float x = (0.685f - 0.05f * c) * w;
                if (x + (seatFx * w - seatFx * w) != x) bad++;
            }
            for (float f : fr) {
                float r = f * h * scale;
                if (r * (100 / 100f) != r) bad++;
            }
        }
        eq(0, bad, "offsets of 0 and a size of 100 % leave the floats unchanged over 10,000 random sizes");
    }
}
