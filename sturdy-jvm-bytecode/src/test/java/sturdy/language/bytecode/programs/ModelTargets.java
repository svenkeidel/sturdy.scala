package sturdy.language.bytecode.programs;

import java.util.*;

// Targets of JDKModelsTest, like JDKModelTargets: every public static method without parameters applies models of
// library methods (generic.JDKModels and the other interfaces of the models, analyses.LibrarySummaries), so that each
// operation of the models is applied by some test (ModelCoverageTest).
public class ModelTargets {
    static final class Item implements Comparable<Item> {
        static int compareCalls = 0;
        final int value;
        Item(int value) { this.value = value; }
        int value() { return value; }
        @Override public int hashCode() { return value; }
        @Override public boolean equals(Object o) { return o instanceof Item && ((Item) o).value == value; }
        @Override public int compareTo(Item o) { compareCalls++; return Integer.compare(value, o.value); }
        @Override public String toString() { return "I" + value; }
    }

    // -------------------------------------------------------------------------------------------------------------
    // boxes and strings

    public static int boxConversions() {
        Byte b = Byte.valueOf((byte) 3);
        Short s = Short.valueOf((short) 4);
        Integer i = 5;
        Long l = Long.valueOf(6L);
        Float f = Float.valueOf(7.5f);
        Double d = 8.5;
        Character c = Character.valueOf('c');
        int r = b.byteValue() + b.shortValue() + b.intValue() + (int) b.longValue() + (int) b.floatValue() + (int) b.doubleValue();
        r += s.byteValue() + s.shortValue() + s.intValue() + (int) s.longValue() + (int) s.floatValue() + (int) s.doubleValue();
        r += i.byteValue() + i.shortValue() + (int) i.longValue() + (int) i.floatValue() + (int) i.doubleValue();
        r += l.byteValue() + l.shortValue() + (int) l.floatValue() + (int) l.doubleValue();
        r += f.byteValue() + f.shortValue() + (int) f.longValue() + (int) f.floatValue() + (int) f.doubleValue();
        r += d.byteValue() + d.shortValue() + d.intValue() + (int) d.longValue() + (int) d.floatValue();
        r += c.charValue();
        String all = b.toString() + s + l + f + d + c + Boolean.TRUE.toString() + Byte.toString((byte) 1) + Integer.toBinaryString(5)
            + Long.toHexString(255L) + Long.toOctalString(8L) + String.valueOf(1.5) + String.valueOf(2.5f) + String.valueOf(3L) + String.valueOf(true)
            + Float.intBitsToFloat(0);
        Boolean z = true;
        String explicit = z.toString() + b.toString() + s.toString() + i.toString() + l.toString() + f.toString() + d.toString() + c.toString();
        return r * 1000 + all.length() + explicit.length() * 1000000;
    }

    public static int stringBuffers() {
        StringBuffer sb = new StringBuffer(16);
        sb.append('a').append(1.5).append(2.5f).append(3L).append((Object) new Item(4)).append(true);
        return sb.length() * 10 + (sb.toString().equals("a1.52.53I4true") ? 1 : 0);
    }

    public static int printStreamPrimitives() {
        java.io.PrintStream out = System.out;
        out.print('c');
        out.print(1.5);
        out.print(2.5f);
        out.print(3);
        out.print(4L);
        out.print("s");
        out.print(true);
        out.print(new char[] { 'x' });
        out.println('c');
        out.println(1.5);
        out.println(2.5f);
        out.println(3);
        out.println(4L);
        out.println(false);
        out.println(new char[] { 'y' });
        out.write('\n');
        java.io.PrintStream same = out.format("%s%n", new Item(5));
        out.flush();
        return same == out ? 1 : 0;
    }

    public static int systemProperties() {
        String old = System.setProperty("sturdy.model.targets", "one");
        String previous = System.setProperty("sturdy.model.targets", "two");
        int r = (old == null ? 1 : 0) + previous.length() * 10 + System.getProperty("sturdy.model.targets").length() * 100;
        System.clearProperty("sturdy.model.targets");
        return r + (System.getProperty("sturdy.model.targets") == null ? 1000 : 0);
    }

    // -------------------------------------------------------------------------------------------------------------
    // arrays

    public static int arraysOfPrimitives() {
        boolean[] z = Arrays.copyOf(new boolean[] { true }, 2);
        byte[] b = Arrays.copyOf(new byte[] { 1 }, 2);
        char[] c = Arrays.copyOf(new char[] { 'a' }, 2);
        short[] s = Arrays.copyOf(new short[] { 2 }, 2);
        long[] l = Arrays.copyOf(new long[] { 3 }, 2);
        float[] f = Arrays.copyOf(new float[] { 4 }, 2);
        double[] d = Arrays.copyOf(new double[] { 5 }, 2);
        int r = (z[0] && !z[1] ? 1 : 0) + b[0] + c[0] + s[0] + (int) l[0] + (int) f[0] + (int) d[0] + b[1] + c[1] + s[1] + (int) l[1];
        boolean[] z2 = Arrays.copyOfRange(new boolean[] { false, true }, 1, 3);
        byte[] b2 = Arrays.copyOfRange(new byte[] { 1, 2 }, 1, 2);
        short[] s2 = Arrays.copyOfRange(new short[] { 1, 3 }, 1, 2);
        int[] i2 = Arrays.copyOfRange(new int[] { 1, 4 }, 1, 2);
        long[] l2 = Arrays.copyOfRange(new long[] { 1, 5 }, 1, 2);
        float[] f2 = Arrays.copyOfRange(new float[] { 1, 6 }, 1, 2);
        double[] d2 = Arrays.copyOfRange(new double[] { 1, 7 }, 1, 2);
        r += (z2[0] && !z2[1] ? 1000 : 0) + b2[0] + s2[0] + i2[0] + (int) l2[0] + (int) f2[0] + (int) d2[0];
        Arrays.fill(z, true);
        Arrays.fill(b, (byte) 2);
        Arrays.fill(c, 'b');
        Arrays.fill(s, (short) 3);
        int[] i = new int[2];
        Arrays.fill(i, 4);
        Arrays.fill(l, 5L);
        Arrays.fill(f, 6f);
        Arrays.fill(d, 7.0);
        r += (z[1] ? 10000 : 0) + b[1] + c[1] + s[1] + i[1] + (int) l[1] + (int) f[1] + (int) d[1];
        Arrays.fill(z, 0, 1, false);
        Arrays.fill(b, 0, 1, (byte) 8);
        Arrays.fill(c, 0, 1, 'c');
        Arrays.fill(s, 0, 1, (short) 9);
        Arrays.fill(l, 0, 1, 10L);
        Arrays.fill(f, 0, 1, 11f);
        Arrays.fill(d, 0, 1, 12.0);
        Item[] items = new Item[2];
        Arrays.fill(items, 1, 2, new Item(13));
        r += (z[0] ? 0 : 100000) + b[0] + c[0] + s[0] + (int) l[0] + (int) f[0] + (int) d[0] + items[1].value() + (items[0] == null ? 1 : 0);
        int bounds = 0;
        try { Arrays.fill(i, 1, 3, 0); } catch (ArrayIndexOutOfBoundsException e) { bounds = 1000000; }
        return r + bounds;
    }

    // java.lang.reflect.Array: the accessors of arrays of primitive values, and multi-dimensional arrays
    public static int reflectiveArrays() {
        Object z = new boolean[1], b = new byte[1], c = new char[1], s = new short[1], i = new int[1], l = new long[1], f = new float[1], d = new double[1];
        java.lang.reflect.Array.setBoolean(z, 0, true);
        java.lang.reflect.Array.setByte(b, 0, (byte) 1);
        java.lang.reflect.Array.setChar(c, 0, 'a');
        java.lang.reflect.Array.setShort(s, 0, (short) 2);
        java.lang.reflect.Array.setInt(i, 0, 3);
        java.lang.reflect.Array.setLong(l, 0, 4L);
        java.lang.reflect.Array.setFloat(f, 0, 5f);
        java.lang.reflect.Array.setDouble(d, 0, 6.0);
        int r = (java.lang.reflect.Array.getBoolean(z, 0) ? 1 : 0) + java.lang.reflect.Array.getByte(b, 0) + java.lang.reflect.Array.getChar(c, 0)
            + java.lang.reflect.Array.getShort(s, 0) + java.lang.reflect.Array.getInt(i, 0) + (int) java.lang.reflect.Array.getLong(l, 0)
            + (int) java.lang.reflect.Array.getFloat(f, 0) + (int) java.lang.reflect.Array.getDouble(d, 0);
        int[][] grid = (int[][]) java.lang.reflect.Array.newInstance(int.class, 2, 3);
        grid[1][2] = 7;
        int wrong = 0;
        try { java.lang.reflect.Array.getInt(z, 0); } catch (IllegalArgumentException e) { wrong = 1000; }
        return r + grid.length * 10 + grid[1].length * 100 + grid[1][2] * 10000 + wrong;
    }

    // -------------------------------------------------------------------------------------------------------------
    // collections

    public static int collectionConstructors() {
        Map<Item, Item> hash = new HashMap<>(8);
        hash.put(new Item(1), new Item(2));
        Map<Item, Item> loadFactor = new HashMap<>(8, 0.5f);
        loadFactor.putAll(hash);
        Map<Item, Item> accessOrder = new LinkedHashMap<>(8, 0.75f, true);
        accessOrder.put(new Item(3), new Item(4));
        Set<Item> set = new HashSet<>(8, 0.5f);
        set.add(new Item(5));
        PriorityQueue<Item> queue = new PriorityQueue<>(4, Comparator.reverseOrder());
        queue.add(new Item(6));
        queue.add(new Item(7));
        TreeSet<Item> sorted = new TreeSet<>(List.of(new Item(8), new Item(9)));
        TreeSet<Item> fromSorted = new TreeSet<>((SortedSet<Item>) sorted);
        TreeMap<Item, Item> sortedMap = new TreeMap<>(Map.of(new Item(10), new Item(11)));
        TreeMap<Item, Item> fromSortedMap = new TreeMap<>((SortedMap<Item, Item>) sortedMap);
        Hashtable<Item, Item> table = new Hashtable<>(4);
        table.put(new Item(12), new Item(13));
        return loadFactor.get(new Item(1)).value() + accessOrder.get(new Item(3)).value() * 10 + set.iterator().next().value() * 100
            + queue.peek().value() * 1000 + fromSorted.first().value() * 10000 + fromSortedMap.firstKey().value() * 100000
            + (table.contains(new Item(13)) ? 1 : 0);
    }

    public static int listAndVectorOperations() {
        ArrayList<Item> list = new ArrayList<>(List.of(new Item(1), new Item(2), new Item(1)));
        list.ensureCapacity(20);
        list.addAll(1, List.of(new Item(3)));
        list.trimToSize();
        int r = list.lastIndexOf(new Item(1)) + list.get(1).value() * 10;
        ListIterator<Item> it = list.listIterator(2);
        r += it.nextIndex() * 100 + it.previousIndex() * 1000 + (it.hasPrevious() ? 10000 : 0);
        Item prev = it.previous();
        it.add(new Item(4));
        r += prev.value() * 100000 + list.size() * 1000000;
        list.removeAll(List.of(new Item(2)));
        list.retainAll(List.of(new Item(1), new Item(4)));
        Vector<Item> v = new Vector<>(List.of(new Item(5), new Item(6), new Item(7)));
        v.setElementAt(new Item(8), 0);
        v.removeElementAt(1);
        boolean removed = v.removeElement(new Item(7));
        Item last = v.lastElement();
        int capacity = v.capacity();
        v.removeAllElements();
        Stack<Item> stack = new Stack<>();
        stack.push(new Item(9));
        stack.push(new Item(10));
        r += stack.search(new Item(9)) * 10000000 + (stack.empty() ? 0 : 1);
        return r + list.size() + last.value() * 100 + (removed ? 1000 : 0) + (capacity > 0 ? 1 : 0) + v.size();
    }

    public static int dequeOperations() {
        LinkedList<Item> list = new LinkedList<>();
        list.offerFirst(new Item(1));
        list.offerLast(new Item(2));
        list.add(new Item(3));
        int r = list.peekFirst().value() + list.peekLast().value() * 10 + list.element().value() * 100 + list.getLast().value() * 1000;
        Iterator<Item> desc = list.descendingIterator();
        r += desc.next().value() * 10000;
        Item first = list.pollFirst(), last = list.pollLast(), removed = list.remove(), none = list.pollFirst();
        ArrayDeque<Item> deque = new ArrayDeque<>(List.of(new Item(4), new Item(5)));
        Item head = deque.removeFirst();
        int empty = 0;
        try { new ArrayDeque<Item>().element(); } catch (NoSuchElementException e) { empty = 1000000; }
        return r + first.value() + last.value() * 10 + removed.value() * 100 + (none == null ? 100000 : 0) + head.value() + empty;
    }

    public static int navigableSets() {
        TreeSet<Item> set = new TreeSet<>(List.of(new Item(1), new Item(3), new Item(5), new Item(7)));
        int r = set.higher(new Item(3)).value() + set.lower(new Item(3)).value() * 10;
        SortedSet<Item> head = set.headSet(new Item(5));
        SortedSet<Item> tail = set.tailSet(new Item(5));
        SortedSet<Item> sub = set.subSet(new Item(3), new Item(7));
        NavigableSet<Item> desc = set.descendingSet();
        r += head.size() * 100 + tail.first().value() * 1000 + sub.last().value() * 10000 + desc.first().value() * 100000;
        r += (set.higher(new Item(7)) == null ? 1000000 : 0) + set.pollFirst().value() + set.pollLast().value();
        return r;
    }

    public static int navigableMaps() {
        TreeMap<Item, Item> map = new TreeMap<>();
        for (int k = 1; k <= 7; k += 2) map.put(new Item(k), new Item(k * 10));
        int r = map.ceilingKey(new Item(2)).value() + map.floorKey(new Item(4)).value() * 10 + map.higherKey(new Item(3)).value() * 100
            + map.lowerKey(new Item(3)).value() * 1000 + map.ceilingEntry(new Item(4)).getValue().value() + map.higherEntry(new Item(5)).getKey().value()
            + map.lowerEntry(new Item(5)).getValue().value() + map.firstEntry().getKey().value() + map.lastEntry().getValue().value();
        SortedMap<Item, Item> sub = map.subMap(new Item(3), new Item(7));
        SortedMap<Item, Item> tail = map.tailMap(new Item(5));
        NavigableSet<Item> keys = map.navigableKeySet();
        NavigableSet<Item> descKeys = map.descendingKeySet();
        NavigableMap<Item, Item> desc = map.descendingMap();
        r += sub.size() * 10000 + tail.firstKey().value() * 100000 + keys.first().value() + descKeys.first().value() + desc.firstKey().value();
        Map.Entry<Item, Item> first = map.pollFirstEntry(), last = map.pollLastEntry();
        @SuppressWarnings("unchecked") TreeMap<Item, Item> copy = (TreeMap<Item, Item>) map.clone();
        map.clear();
        return r + first.getKey().value() + last.getKey().value() + copy.size() * 1000000 + (map.isEmpty() ? 1 : 0)
            + (first.toString().equals("I1=I10") ? 1 : 0);
    }

    public static int collectionsWrappers() {
        List<Item> list = new ArrayList<>(List.of(new Item(1), new Item(2), new Item(3)));
        java.util.Collections.shuffle(list);
        int sum = 0;
        for (Item i : list) sum += i.value();
        Collection<Item> sync = java.util.Collections.synchronizedCollection(list);
        Set<Item> syncSet = java.util.Collections.synchronizedSet(new HashSet<>(list));
        Map<Item, Item> syncMap = java.util.Collections.synchronizedMap(new HashMap<>(Map.of(new Item(4), new Item(5))));
        Collection<Item> unmodifiable = java.util.Collections.unmodifiableCollection(list);
        SortedSet<Item> sortedSet = java.util.Collections.unmodifiableSortedSet(new TreeSet<>(list));
        SortedMap<Item, Item> sortedMap = java.util.Collections.unmodifiableSortedMap(new TreeMap<>(syncMap));
        int ro = 0;
        try { unmodifiable.add(new Item(9)); } catch (UnsupportedOperationException e) { ro = 1000000; }
        return sum + sync.size() * 10 + (syncSet.contains(new Item(2)) ? 100 : 0) + syncMap.get(new Item(4)).value() * 1000
            + sortedSet.first().value() * 10000 + sortedMap.firstKey().value() * 100000 + ro;
    }

    public static int enumSetFactories() {
        EnumSet<Day> three = EnumSet.of(Day.MO, Day.TU, Day.WE);
        EnumSet<Day> four = EnumSet.of(Day.MO, Day.TU, Day.WE, Day.TH);
        EnumSet<Day> five = EnumSet.of(Day.MO, Day.TU, Day.WE, Day.TH, Day.FR);
        EnumSet<Day> many = EnumSet.of(Day.SA, Day.SU, Day.MO);
        EnumSet<Day> varargs = EnumSet.of(Day.SA, new Day[] { Day.SU });
        EnumSet<Day> copy = EnumSet.copyOf(three);
        int r = 0;
        for (Day d : varargs) r += d.ordinal();
        return three.size() + four.size() * 10 + five.size() * 100 + many.size() * 1000 + copy.size() * 10000 + r * 100000;
    }

    public static int immutableFactories() {
        Item a = new Item(1), b = new Item(2), c = new Item(3), d = new Item(4), e = new Item(5), f = new Item(6), g = new Item(7), h = new Item(8),
            i = new Item(9), j = new Item(10), k = new Item(11);
        int r = List.of().size() + List.of(a, b, c, d).get(3).value() + List.of(a, b, c, d, e).get(4).value() + List.of(a, b, c, d, e, f).get(5).value()
            + List.of(a, b, c, d, e, f, g).get(6).value() + List.of(a, b, c, d, e, f, g, h).get(7).value() + List.of(a, b, c, d, e, f, g, h, i).get(8).value()
            + List.of(a, b, c, d, e, f, g, h, i, j).get(9).value();
        r += Set.of(a, b, c).size() + Set.of(a, b, c, d).size() + Set.of(a, b, c, d, e).size() + Set.of(a, b, c, d, e, f).size()
            + Set.of(a, b, c, d, e, f, g).size() + Set.of(a, b, c, d, e, f, g, h).size() + Set.of(a, b, c, d, e, f, g, h, i).size()
            + Set.of(a, b, c, d, e, f, g, h, i, j).size() + Set.of(a, b, c, d, e, f, g, h, i, j, k).size();
        r += Map.of().size() + Map.of(a, b).get(a).value() + Map.of(a, b, c, d, e, f).get(e).value() + Map.of(a, b, c, d, e, f, g, h).get(g).value()
            + Map.of(a, a, b, b, c, c, d, d, e, e).get(e).value() + Map.of(a, a, b, b, c, c, d, d, e, e, f, f).get(f).value()
            + Map.of(a, a, b, b, c, c, d, d, e, e, f, f, g, g).get(g).value() + Map.of(a, a, b, b, c, c, d, d, e, e, f, f, g, g, h, h).get(h).value()
            + Map.of(a, a, b, b, c, c, d, d, e, e, f, f, g, g, h, h, i, i).get(i).value()
            + Map.of(a, a, b, b, c, c, d, d, e, e, f, f, g, g, h, h, i, i, j, j).get(j).value();
        int dup = 0;
        try { Set.of(a, a, b); } catch (IllegalArgumentException ex) { dup = 1000000; }
        return r + dup;
    }

    public static int objectsChecks() {
        Item a = new Item(1);
        int r = Objects.requireNonNull(a, "a").value() + Objects.requireNonNull(a, () -> "a").value() * 10
            + Objects.requireNonNullElse(null, a).value() * 100;
        int npe = 0;
        try { Objects.requireNonNull(null, "message"); } catch (NullPointerException e) { npe = e.getMessage().length() * 1000; }
        try { Objects.requireNonNull(null, () -> "supplied"); } catch (NullPointerException e) { npe += e.getMessage().length() * 100000; }
        return r + npe;
    }

    public static int threadLocalsAndReferences() {
        ThreadLocal<Item> local = new ThreadLocal<>();
        local.set(new Item(1));
        int r = local.get().value();
        local.remove();
        r += local.get() == null ? 10 : 0;
        java.lang.ref.ReferenceQueue<Item> queue = new java.lang.ref.ReferenceQueue<>();
        Item strong = new Item(2);
        java.lang.ref.WeakReference<Item> weak = new java.lang.ref.WeakReference<>(strong, queue);
        boolean enqueued = weak.enqueue();
        r += (enqueued ? 100 : 0) + (weak.isEnqueued() ? 1000 : 0) + (weak.get() == null ? 10000 : 0) + (queue.poll() == weak ? 100000 : 0);
        return r + strong.value();
    }

    public static int threadConstructors() {
        Runnable task = () -> { };
        ThreadGroup group = Thread.currentThread().getThreadGroup();
        Thread a = new Thread(task, "a");
        Thread b = new Thread(group, task);
        Thread c = new Thread(group, task, "c");
        Thread d = new Thread(group, task, "d", 0);
        Thread e = new Thread(group, task, "e", 0, false);
        return a.getName().length() + (b.getThreadGroup() == group ? 10 : 0) + c.getName().length() * 100 + d.getName().length() * 1000
            + e.getName().length() * 10000;
    }

    // -------------------------------------------------------------------------------------------------------------
    // reflection

    public static class Fields {
        public boolean z = true;
        public byte b = 1;
        public char c = 'c';
        public short s = 2;
        public long l = 3;
        public float f = 4;
        public double d = 5;
        public int i = 6;
        public static int counter = 7;
        public Fields() { }
        public Fields(int i) { this.i = i; }
        public int twice(int x) { return 2 * x; }
        public static class Nested { }
        class Inner { }
    }

    public static int reflectiveFields() throws ReflectiveOperationException {
        Fields o = new Fields();
        Class<?> c = Fields.class;
        java.lang.reflect.Field z = c.getField("z"), b = c.getField("b"), ch = c.getField("c"), s = c.getField("s"), l = c.getField("l"),
            f = c.getField("f"), d = c.getField("d");
        z.setBoolean(o, false);
        b.setByte(o, (byte) 10);
        ch.setChar(o, 'd');
        s.setShort(o, (short) 20);
        l.setLong(o, 30L);
        f.setFloat(o, 40f);
        d.setDouble(o, 50.0);
        int r = (z.getBoolean(o) ? 1 : 0) + b.getByte(o) + ch.getChar(o) + s.getShort(o) + (int) l.getLong(o) + (int) f.getFloat(o) + (int) d.getDouble(o);
        r += (z.getDeclaringClass() == c ? 1000 : 0) + (z.getType() == boolean.class ? 10000 : 0) + z.getModifiers() * 100000;
        int wrong = 0;
        try { z.getInt(o); } catch (IllegalArgumentException e) { wrong = 1000000; }
        return r + wrong + c.getFields().length * 10000000 + c.getDeclaredFields().length;
    }

    public static int reflectiveMembers() throws ReflectiveOperationException {
        Class<?> c = Class.forName("sturdy.language.bytecode.programs.ModelTargets$Fields", true, ModelTargets.class.getClassLoader());
        java.lang.reflect.Constructor<?> k = c.getConstructor(int.class);
        java.lang.reflect.Method m = c.getMethod("twice", int.class);
        int r = k.getParameterCount() + (k.getDeclaringClass() == c ? 10 : 0) + k.getModifiers() * 100 + k.getName().length() * 1000
            + m.getParameterCount() * 10000 + (m.getReturnType() == int.class ? 100000 : 0);
        m.setAccessible(true);
        boolean accessible = k.trySetAccessible();
        Class<?>[] nested = c.getDeclaredClasses();
        return r + (accessible ? 1000000 : 0) + nested.length * 10000000 + (Day.class.isEnum() ? 1 : 0) + (c.isEnum() ? 2 : 0)
            + Fields.Nested.class.getSimpleName().length();
    }

    enum Day { MO, TU, WE, TH, FR, SA, SU }

    // -------------------------------------------------------------------------------------------------------------
    // method handles

    static int seven() { return 7; }
    static String shout(String s) { return s + "!"; }
    public static int staticCounter = 3;
    static int lambdaRuns = 0;

    static class Base { String who() { return "base"; } }
    static class Derived extends Base {
        @Override String who() { return "derived"; }
        static java.lang.invoke.MethodHandle superWhoReflected() throws ReflectiveOperationException {
            return java.lang.invoke.MethodHandles.lookup().unreflectSpecial(Base.class.getDeclaredMethod("who"), Derived.class);
        }
        static java.lang.invoke.MethodHandle superWho() throws ReflectiveOperationException {
            return java.lang.invoke.MethodHandles.lookup().findSpecial(Base.class, "who",
                java.lang.invoke.MethodType.methodType(String.class), Derived.class);
        }
    }

    public static int methodTypes() {
        java.lang.invoke.MethodType t = java.lang.invoke.MethodType.methodType(int.class, new Class<?>[] { String.class, long.class });
        java.lang.invoke.MethodType u = java.lang.invoke.MethodType.methodType(void.class, t);
        int r = t.parameterCount() + (t.parameterType(1) == long.class ? 10 : 0) + (t.returnType() == int.class ? 100 : 0)
            + (u.returnType() == void.class ? 1000 : 0) + (t.hasPrimitives() ? 10000 : 0);
        int n = t.changeReturnType(String.class).toString().length();
        n += t.dropParameterTypes(0, 1).parameterCount();
        n += t.erase().parameterCount();
        n += t.generic().parameterCount();
        n += java.lang.invoke.MethodType.genericMethodType(2).parameterCount();
        n += t.insertParameterTypes(0, new Class<?>[] { char.class }).parameterCount();
        n += t.wrap().parameterCount();
        n += t.wrap().unwrap().parameterCount();
        n += t.toMethodDescriptorString().length();
        return r + n * 100000;
    }

    public static int methodHandleAdapters() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.MethodHandle asList = lookup.findStatic(Arrays.class, "asList",
            java.lang.invoke.MethodType.methodType(List.class, Object[].class));
        java.lang.invoke.MethodHandle fixed = asList.asFixedArity();
        java.lang.invoke.MethodHandle collector = fixed.asCollector(Object[].class, 2);
        java.lang.invoke.MethodHandle collectorAt = fixed.asCollector(0, Object[].class, 1);
        java.lang.invoke.MethodHandle varargs = fixed.asVarargsCollector(Object[].class);
        java.lang.invoke.MethodHandle withVarargs = fixed.withVarargs(true);
        java.lang.invoke.MethodHandle concat = lookup.findVirtual(String.class, "concat",
            java.lang.invoke.MethodType.methodType(String.class, String.class));
        java.lang.invoke.MethodHandle spreader = concat.asSpreader(1, Object[].class, 1);
        int r = ((List<?>) collector.invoke("a", "b")).size() + ((List<?>) collectorAt.invoke("c")).size() * 10
            + ((List<?>) varargs.invoke("d", "e", "f")).size() * 100 + ((List<?>) withVarargs.invoke("g")).size() * 1000
            + ((String) spreader.invoke("x", new Object[] { "y" })).length() * 10000
            + ((String) concat.invokeWithArguments(List.of("p", "q"))).length() * 100000 + concat.type().parameterCount() * 1000000;
        return r;
    }

    public static int methodHandleLookups() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.MethodHandle bound = lookup.bind("ab", "concat", java.lang.invoke.MethodType.methodType(String.class, String.class));
        java.lang.invoke.MethodHandle getter = lookup.findStaticGetter(ModelTargets.class, "staticCounter", int.class);
        java.lang.invoke.MethodHandle twice = lookup.unreflect(Fields.class.getMethod("twice", int.class));
        java.lang.invoke.MethodHandle make = lookup.unreflectConstructor(Fields.class.getConstructor(int.class));
        java.lang.invoke.MethodHandle get = lookup.unreflectGetter(Fields.class.getField("i"));
        java.lang.invoke.MethodHandle set = lookup.unreflectSetter(Fields.class.getField("i"));
        java.lang.invoke.MethodHandle special = Derived.superWhoReflected();
        Fields f = (Fields) make.invoke(5);
        set.invoke(f, 8);
        int r = ((String) bound.invoke("c")).length() + (int) getter.invoke() * 10 + (int) twice.invoke(f, 3) * 100 + (int) get.invoke(f) * 1000
            + ((String) special.invoke(new Derived())).length() * 10000;
        java.lang.invoke.MethodHandle superWho = Derived.superWho();
        r += ((String) superWho.invoke(new Derived())).length() * 100000;
        java.lang.invoke.MethodHandles.Lookup pub = java.lang.invoke.MethodHandles.publicLookup();
        java.lang.invoke.MethodHandles.Lookup priv = java.lang.invoke.MethodHandles.privateLookupIn(Fields.class, lookup);
        return r + (lookup.lookupClass() == ModelTargets.class ? 1000000 : 0) + (priv.lookupModes() != 0 ? 1 : 0) + (pub.lookupModes() != 0 ? 2 : 0);
    }

    // Lookup.findClass finds the class of a binary name, as Class.forName; the handle of its constructor creates objects
    // of that class only (and not of every class of the program)
    public static int lookupFindClass() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        Class<?> c = lookup.findClass("sturdy.language.bytecode.programs.ModelTargets$Fields");
        java.lang.invoke.MethodHandle make = lookup.findConstructor(c, java.lang.invoke.MethodType.methodType(void.class, int.class));
        Fields f = (Fields) make.invoke(4);
        return f.twice(f.i);
    }

    public static int methodHandleCombinators() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.MethodHandle shout = lookup.findStatic(ModelTargets.class, "shout", java.lang.invoke.MethodType.methodType(String.class, String.class));
        java.lang.invoke.MethodHandle seven = lookup.findStatic(ModelTargets.class, "seven", java.lang.invoke.MethodType.methodType(int.class));
        int[] array = (int[]) java.lang.invoke.MethodHandles.arrayConstructor(int[].class).invoke(3);
        java.lang.invoke.MethodHandles.arrayElementSetter(int[].class).invoke(array, 1, 9);
        int r = (int) java.lang.invoke.MethodHandles.arrayElementGetter(int[].class).invoke(array, 1)
            + (int) java.lang.invoke.MethodHandles.arrayLength(int[].class).invoke(array) * 10;
        java.lang.invoke.MethodHandle dropped = java.lang.invoke.MethodHandles.dropArguments(seven, 0, List.of(String.class));
        java.lang.invoke.MethodHandle filtered = java.lang.invoke.MethodHandles.filterArguments(shout, 0, shout);
        java.lang.invoke.MethodHandle folded = java.lang.invoke.MethodHandles.foldArguments(
            java.lang.invoke.MethodHandles.dropArguments(shout, 1, String.class), shout);
        java.lang.invoke.MethodHandle identity = java.lang.invoke.MethodHandles.identity(String.class);
        java.lang.invoke.MethodHandle empty = java.lang.invoke.MethodHandles.empty(java.lang.invoke.MethodType.methodType(int.class, String.class));
        java.lang.invoke.MethodHandle zero = java.lang.invoke.MethodHandles.zero(long.class);
        java.lang.invoke.MethodHandle cast = java.lang.invoke.MethodHandles.explicitCastArguments(seven, java.lang.invoke.MethodType.methodType(long.class));
        java.lang.invoke.MethodHandle invoker = java.lang.invoke.MethodHandles.invoker(java.lang.invoke.MethodType.methodType(int.class));
        java.lang.invoke.MethodHandle exact = java.lang.invoke.MethodHandles.exactInvoker(java.lang.invoke.MethodType.methodType(int.class));
        r += (int) dropped.invoke("x") * 100 + ((String) filtered.invoke("a")).length() * 1000 + ((String) folded.invoke("b")).length() * 10000
            + ((String) identity.invoke("id")).length() + (int) empty.invoke("e") + (int) (long) zero.invoke() + (int) (long) cast.invoke()
            + (int) invoker.invoke(seven) + (int) exact.invokeExact(seven);
        return r;
    }

    public static int throwingHandles() throws Throwable {
        java.lang.invoke.MethodHandle thrower = java.lang.invoke.MethodHandles.throwException(int.class, IllegalStateException.class);
        try { int unused = (int) thrower.invoke(new IllegalStateException()); } catch (IllegalStateException e) { return 1; }
        return 0;
    }

    public static int callSites() throws Throwable {
        java.lang.invoke.MethodHandle seven = java.lang.invoke.MethodHandles.lookup().findStatic(ModelTargets.class, "seven",
            java.lang.invoke.MethodType.methodType(int.class));
        java.lang.invoke.CallSite site = new java.lang.invoke.ConstantCallSite(seven);
        return (int) site.dynamicInvoker().invoke() + (int) site.getTarget().invoke() * 10;
    }

    // a serializable lambda (LambdaMetafactory.altMetafactory) and StringConcatFactory.makeConcat
    public static int lambdaFactories() throws Throwable {
        Runnable r = (Runnable & java.io.Serializable) () -> lambdaRuns++;
        r.run();
        java.util.function.IntSupplier marked = (java.util.function.IntSupplier & Cloneable) () -> 4;
        java.lang.invoke.CallSite concat = java.lang.invoke.StringConcatFactory.makeConcat(java.lang.invoke.MethodHandles.lookup(), "concat",
            java.lang.invoke.MethodType.methodType(String.class, String.class, int.class));
        String s = (String) concat.getTarget().invoke("n", 5);
        return lambdaRuns + marked.getAsInt() * 10 + s.length() * 100 + (r instanceof java.io.Serializable ? 1000 : 0);
    }

    // -------------------------------------------------------------------------------------------------------------
    // VarHandles (and the methods of Unsafe that implement them)

    static class Cells {
        volatile int i = 1;
        volatile long l = 2;
        volatile Object o = "o";
        volatile boolean z = false;
        volatile byte b = 3;
        volatile char c = 'c';
        volatile short s = 4;
        volatile float f = 5;
        volatile double d = 6;
    }

    public static int varHandleAccessModes() throws ReflectiveOperationException {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.VarHandle I = lookup.findVarHandle(Cells.class, "i", int.class);
        java.lang.invoke.VarHandle L = lookup.findVarHandle(Cells.class, "l", long.class);
        java.lang.invoke.VarHandle O = lookup.findVarHandle(Cells.class, "o", Object.class);
        Cells c = new Cells();
        int r = (int) I.getVolatile(c) + (int) I.getAcquire(c) + (int) I.getOpaque(c);
        I.setVolatile(c, 2);
        I.setRelease(c, 3);
        I.setOpaque(c, 4);
        r += (int) I.compareAndExchange(c, 4, 5) + (int) I.compareAndExchangeAcquire(c, 5, 6) + (int) I.compareAndExchangeRelease(c, 6, 7);
        r += (I.weakCompareAndSet(c, 7, 8) ? 1 : 0) + (I.weakCompareAndSetAcquire(c, 8, 9) ? 1 : 0) + (I.weakCompareAndSetRelease(c, 9, 10) ? 1 : 0)
            + (I.weakCompareAndSetPlain(c, 10, 11) ? 1 : 0);
        r += (int) I.getAndSet(c, 1) + (int) I.getAndSetAcquire(c, 2) + (int) I.getAndSetRelease(c, 3);
        r += (int) I.getAndAdd(c, 1) + (int) I.getAndAddAcquire(c, 1) + (int) I.getAndAddRelease(c, 1);
        r += (int) I.getAndBitwiseOr(c, 1) + (int) I.getAndBitwiseOrAcquire(c, 2) + (int) I.getAndBitwiseOrRelease(c, 4);
        r += (int) I.getAndBitwiseAnd(c, 6) + (int) I.getAndBitwiseAndAcquire(c, 7) + (int) I.getAndBitwiseAndRelease(c, 7);
        r += (int) I.getAndBitwiseXor(c, 1) + (int) I.getAndBitwiseXorAcquire(c, 1) + (int) I.getAndBitwiseXorRelease(c, 1);
        r += (int) (long) L.compareAndExchange(c, 2L, 3L) + ((String) O.compareAndExchange(c, "o", "p")).length();
        java.lang.invoke.VarHandle.fullFence();
        java.lang.invoke.VarHandle.acquireFence();
        java.lang.invoke.VarHandle.releaseFence();
        java.lang.invoke.VarHandle.loadLoadFence();
        java.lang.invoke.VarHandle.storeStoreFence();
        return r * 100 + c.i + (int) c.l * 10;
    }

    public static int varHandlesOfPrimitiveFields() throws ReflectiveOperationException {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        Cells c = new Cells();
        java.lang.invoke.VarHandle Z = lookup.findVarHandle(Cells.class, "z", boolean.class);
        java.lang.invoke.VarHandle B = lookup.findVarHandle(Cells.class, "b", byte.class);
        java.lang.invoke.VarHandle C = lookup.findVarHandle(Cells.class, "c", char.class);
        java.lang.invoke.VarHandle S = lookup.findVarHandle(Cells.class, "s", short.class);
        java.lang.invoke.VarHandle F = lookup.findVarHandle(Cells.class, "f", float.class);
        java.lang.invoke.VarHandle D = lookup.findVarHandle(Cells.class, "d", double.class);
        Z.setVolatile(c, true);
        B.setVolatile(c, (byte) 7);
        C.setVolatile(c, 'd');
        S.setVolatile(c, (short) 8);
        F.setVolatile(c, 9f);
        D.setVolatile(c, 10.0);
        int r = ((boolean) Z.getVolatile(c) ? 1 : 0) + (byte) B.getVolatile(c) + (char) C.getVolatile(c) + (short) S.getVolatile(c)
            + (int) (float) F.getVolatile(c) + (int) (double) D.getVolatile(c);
        Z.set(c, false);
        F.set(c, 1f);
        D.set(c, 2.0);
        C.set(c, 'e');
        r += ((boolean) Z.get(c) ? 1 : 0) + (int) (float) F.get(c) + (int) (double) D.get(c) + (char) C.get(c);
        java.lang.invoke.VarHandle A = java.lang.invoke.MethodHandles.arrayElementVarHandle(int[].class);
        int[] array = new int[2];
        A.setVolatile(array, 1, 5);
        return r + (int) A.getVolatile(array, 1) * 1000;
    }

    static sun.misc.Unsafe theUnsafe() throws ReflectiveOperationException {
        java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (sun.misc.Unsafe) f.get(null);
    }

    @SuppressWarnings("removal")
    public static int unsafeFieldAccesses() throws ReflectiveOperationException {
        sun.misc.Unsafe u = theUnsafe();
        Cells c = (Cells) u.allocateInstance(Cells.class);
        long z = u.objectFieldOffset(Cells.class.getDeclaredField("z")), b = u.objectFieldOffset(Cells.class.getDeclaredField("b")),
            ch = u.objectFieldOffset(Cells.class.getDeclaredField("c")), s = u.objectFieldOffset(Cells.class.getDeclaredField("s")),
            f = u.objectFieldOffset(Cells.class.getDeclaredField("f")), d = u.objectFieldOffset(Cells.class.getDeclaredField("d"));
        u.putBoolean(c, z, true);
        u.putChar(c, ch, 'x');
        u.putFloat(c, f, 2f);
        u.putDouble(c, d, 3.0);
        int r = (u.getBoolean(c, z) ? 1 : 0) + u.getChar(c, ch) + (int) u.getFloat(c, f) + (int) u.getDouble(c, d);
        u.putBooleanVolatile(c, z, false);
        u.putByteVolatile(c, b, (byte) 4);
        u.putCharVolatile(c, ch, 'y');
        u.putShortVolatile(c, s, (short) 5);
        u.putFloatVolatile(c, f, 6f);
        u.putDoubleVolatile(c, d, 7.0);
        r += (u.getBooleanVolatile(c, z) ? 1 : 0) + u.getByteVolatile(c, b) + u.getCharVolatile(c, ch) + u.getShortVolatile(c, s)
            + (int) u.getFloatVolatile(c, f) + (int) u.getDoubleVolatile(c, d);
        return r * 10 + c.i;
    }

    // -------------------------------------------------------------------------------------------------------------
    // the file system (FileSystemModels) and channels

    static java.nio.file.Path scratch(String name) {
        return java.nio.file.Paths.get(System.getProperty("java.io.tmpdir"), "sturdy-model-targets-" + name);
    }

    public static int fileAttributes() throws java.io.IOException {
        java.nio.file.Path p = scratch("attributes.txt");
        java.nio.file.Files.write(p, new byte[] { 1, 2, 3 });
        java.io.File f = p.toFile();
        int r = (f.getTotalSpace() > 0 ? 1 : 0) + (f.setLastModified(1000000L) ? 10 : 0) + (f.setExecutable(true) ? 100 : 0)
            + (f.setReadOnly() ? 1000 : 0) + (f.setWritable(true) ? 10000 : 0);
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            r += in.readAllBytes().length * 100000;
        }
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f, true)) {
            out.write(4);
            out.getFD().sync();
        }
        java.nio.file.Files.setPosixFilePermissions(p, java.nio.file.attribute.PosixFilePermissions.fromString("rw-r-----"));
        java.nio.file.Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.fromMillis(2000000L));
        java.nio.file.attribute.PosixFileAttributes attrs = java.nio.file.Files.readAttributes(p, java.nio.file.attribute.PosixFileAttributes.class);
        r += (attrs.owner().getName().length() > 0 ? 1000000 : 0) + (attrs.group().getName().length() > 0 ? 2000000 : 0)
            + (java.nio.file.Files.getLastModifiedTime(p).toMillis() == 2000000L ? 4000000 : 0) + (int) java.nio.file.Files.size(p);
        java.nio.file.Files.delete(p);
        return r;
    }

    public static int fileLinks() throws java.io.IOException {
        java.nio.file.Path target = scratch("link-target.txt");
        java.nio.file.Path hard = scratch("hard-link.txt");
        java.nio.file.Path soft = scratch("soft-link.txt");
        java.nio.file.Files.deleteIfExists(hard);
        java.nio.file.Files.deleteIfExists(soft);
        java.nio.file.Files.write(target, new byte[] { 5 });
        java.nio.file.Files.createLink(hard, target);
        java.nio.file.Files.createSymbolicLink(soft, target);
        int r = (java.nio.file.Files.readSymbolicLink(soft).equals(target) ? 1 : 0) + (soft.toRealPath().equals(target.toRealPath()) ? 10 : 0)
            + (java.nio.file.Files.isSymbolicLink(soft) ? 100 : 0) + java.nio.file.Files.readAllBytes(hard)[0] * 1000;
        int dir = 0;
        try { java.nio.file.Files.readAllBytes(java.nio.file.Paths.get(System.getProperty("java.io.tmpdir"))); }
        catch (java.io.IOException e) { dir = 100000; }
        java.nio.file.Files.delete(soft);
        java.nio.file.Files.delete(hard);
        java.nio.file.Files.delete(target);
        return r + dir;
    }


    public static int fileChannels() throws java.io.IOException {
        java.nio.file.Path p = scratch("channel.bin");
        int r;
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(p, java.nio.file.StandardOpenOption.CREATE,
                java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            int written = ch.write(java.nio.ByteBuffer.wrap(new byte[] { 1, 2, 3, 4 }), 2);
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(2);
            int read = ch.read(buf, 4);
            ch.force(true);
            r = written + read * 10 + buf.get(0) * 100;
        }
        java.nio.file.Files.delete(p);
        return r;
    }


    // Unsafe.copySwapMemory0: a direct buffer in the byte order that is not the native one
    public static int swappedDirectBuffer() {
        java.nio.ByteBuffer direct = java.nio.ByteBuffer.allocateDirect(8).order(java.nio.ByteOrder.nativeOrder() == java.nio.ByteOrder.BIG_ENDIAN
            ? java.nio.ByteOrder.LITTLE_ENDIAN : java.nio.ByteOrder.BIG_ENDIAN);
        direct.asIntBuffer().put(new int[] { 1, 2 });
        int[] back = new int[2];
        direct.asIntBuffer().get(back);
        return back[0] + back[1] * 10 + direct.get(3) * 100;
    }

    // -------------------------------------------------------------------------------------------------------------
    // XML

    static final String XML = "<a><b>hi</b><c/></a>";

    static final class Counter extends org.xml.sax.helpers.DefaultHandler {
        int elements = 0;
        @Override public void startElement(String uri, String local, String qName, org.xml.sax.Attributes attributes) { elements++; }
    }

    @SuppressWarnings("deprecation")
    static final class Sax1 extends org.xml.sax.HandlerBase {
        int elements = 0;
        @Override public void startElement(String name, org.xml.sax.AttributeList attributes) { elements++; }
    }

    static final class Resolver implements org.xml.sax.EntityResolver {
        int calls = 0;
        @Override public org.xml.sax.InputSource resolveEntity(String publicId, String systemId) { calls++; return null; }
    }

    static java.io.InputStream xmlStream() { return new java.io.ByteArrayInputStream(XML.getBytes()); }

    static java.io.File xmlFile() throws java.io.IOException {
        java.nio.file.Path p = scratch("doc.xml");
        java.nio.file.Files.writeString(p, XML);
        return p.toFile();
    }

    public static int documentBuilderInputs() throws Exception {
        javax.xml.parsers.DocumentBuilder builder = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder();
        builder.setEntityResolver(new Resolver());
        java.io.File f = xmlFile();
        int r = builder.parse(f).getDocumentElement().getChildNodes().getLength() + builder.parse(xmlStream()).getDocumentElement().getTagName().length() * 10
            + builder.parse(xmlStream(), "file:/doc.xml").getElementsByTagName("b").getLength() * 100
            + builder.parse(f.toURI().toString()).getElementsByTagName("c").getLength() * 1000;
        f.delete();
        return r;
    }

    @SuppressWarnings("deprecation")
    public static int saxParserInputs() throws Exception {
        javax.xml.parsers.SAXParser parser = javax.xml.parsers.SAXParserFactory.newInstance().newSAXParser();
        java.io.File f = xmlFile();
        Counter a = new Counter(), b = new Counter(), c = new Counter(), d = new Counter();
        Sax1 e = new Sax1(), g = new Sax1(), h = new Sax1(), i = new Sax1(), j = new Sax1();
        parser.parse(f, a);
        parser.parse(xmlStream(), b);
        parser.parse(xmlStream(), c, "file:/doc.xml");
        parser.parse(f.toURI().toString(), d);
        parser.parse(f, e);
        parser.parse(xmlStream(), g);
        parser.parse(xmlStream(), h, "file:/doc.xml");
        parser.parse(f.toURI().toString(), i);
        parser.parse(new org.xml.sax.InputSource(new java.io.StringReader(XML)), j);
        f.delete();
        return a.elements + b.elements + c.elements + d.elements + (e.elements + g.elements + h.elements + i.elements + j.elements) * 100;
    }

    @SuppressWarnings("deprecation")
    public static int saxReaders() throws Exception {
        javax.xml.parsers.SAXParser parser = javax.xml.parsers.SAXParserFactory.newInstance().newSAXParser();
        org.xml.sax.Parser sax1 = parser.getParser();
        Sax1 handler = new Sax1();
        Resolver resolver = new Resolver();
        sax1.setDocumentHandler(handler);
        sax1.setDTDHandler(handler);
        sax1.setEntityResolver(resolver);
        sax1.setErrorHandler(handler);
        sax1.parse(new org.xml.sax.InputSource(new java.io.StringReader(XML)));
        java.io.File f = xmlFile();
        sax1.parse(f.toURI().toString());
        org.xml.sax.XMLReader reader = org.xml.sax.helpers.XMLReaderFactory.createXMLReader();
        org.xml.sax.XMLReader named = org.xml.sax.helpers.XMLReaderFactory.createXMLReader("com.sun.org.apache.xerces.internal.parsers.SAXParser");
        Counter counter = new Counter();
        reader.setContentHandler(counter);
        reader.setDTDHandler(counter);
        reader.setEntityResolver(resolver);
        reader.setErrorHandler(counter);
        reader.parse(f.toURI().toString());
        named.setContentHandler(counter);
        named.parse(new org.xml.sax.InputSource(new java.io.StringReader(XML)));
        f.delete();
        return handler.elements + counter.elements * 10;
    }

    static int nonNull(Object... objects) {
        int r = 0;
        for (Object o : objects) if (o != null) r++;
        return r;
    }

    public static int staxFactories() {
        return nonNull(javax.xml.stream.XMLEventFactory.newFactory(), javax.xml.stream.XMLEventFactory.newInstance(),
            javax.xml.stream.XMLInputFactory.newFactory(), javax.xml.stream.XMLInputFactory.newInstance(),
            javax.xml.stream.XMLOutputFactory.newFactory(), javax.xml.stream.XMLOutputFactory.newInstance());
    }


    public static int transformerFactory() {
        return nonNull(javax.xml.transform.TransformerFactory.newInstance());
    }


    public static int xpathFactories() throws Exception {
        return nonNull(javax.xml.xpath.XPathFactory.newInstance(), javax.xml.xpath.XPathFactory.newInstance(javax.xml.xpath.XPathFactory.DEFAULT_OBJECT_MODEL_URI));
    }


    // -------------------------------------------------------------------------------------------------------------
    // services, drivers and the natives of the runtime

    public static int serviceLoaders() {
        ClassLoader loader = ModelTargets.class.getClassLoader();
        int r = 0;
        java.util.ServiceLoader<JDKModelTargets.Plugin> withLoader = java.util.ServiceLoader.load(JDKModelTargets.Plugin.class, loader);
        for (JDKModelTargets.Plugin p : withLoader) r += p.id();
        withLoader.reload();
        for (JDKModelTargets.Plugin p : withLoader) r += p.id() * 10;
        return r;
    }



    public static int driverManagerVariants() throws Exception {
        JDKModelTargets.TestDriver d = new JDKModelTargets.TestDriver();
        java.sql.DriverManager.registerDriver(d, () -> { });
        int r = 0;
        try { java.sql.DriverManager.getConnection("jdbc:test:a", "user", "password"); } catch (java.sql.SQLException e) { r += 1; }
        try { java.sql.DriverManager.getConnection("jdbc:test:bb", new java.util.Properties()); } catch (java.sql.SQLException e) { r += 10; }
        int drivers = 0;
        for (java.util.Enumeration<java.sql.Driver> e = java.sql.DriverManager.getDrivers(); e.hasMoreElements(); e.nextElement()) drivers++;
        java.sql.DriverManager.deregisterDriver(d);
        return r + d.last.value() * 100 + (drivers > 0 ? 10000 : 0);
    }

    static int depth(int n, StackWalker walker) {
        if (n > 0) return depth(n - 1, walker);
        int[] frames = { 0 };
        walker.forEach(f -> frames[0]++);
        return frames[0];
    }

    public static int stackWalkerForEach() {
        return depth(20, StackWalker.getInstance()) > 20 ? 1 : 0;
    }

    public static int timeZone() {
        return java.util.TimeZone.getDefault().getID().length() > 0 ? 1 : 0;
    }

    public static int processChildren() {
        return ProcessHandle.current().children().count() >= 0 ? 1 : 0;
    }



    public static int virtualThread() {
        Thread virtual = Thread.ofVirtual().unstarted(() -> { });
        return virtual.isVirtual() ? 1 : 0;
    }


    // -------------------------------------------------------------------------------------------------------------
    // summaries (analyses.LibrarySummaries)

    static final class Seq implements CharSequence {
        static int calls = 0;
        @Override public int length() { calls++; return 2; }
        @Override public char charAt(int index) { calls++; return 'q'; }
        @Override public CharSequence subSequence(int start, int end) { calls++; return "q"; }
        @Override public String toString() { calls++; return "qq"; }
    }

    // a builder that the analysis does not track (the result of a method without a model): its methods are summarized
    static StringBuilder untracked(StringBuilder sb) { return java.util.Optional.of(sb).get(); }
    static StringBuffer untracked(StringBuffer sb) { return java.util.Optional.of(sb).get(); }

    public static int stringBuilderSummaries() {
        Seq.calls = 0;
        StringBuilder sb = untracked(new StringBuilder("abcdef"));
        sb.append(new Seq()).append(new Seq(), 0, 1).append(new char[] { 'x' }).insert(1, new char[] { 'y' }).insert(0, (CharSequence) new Seq())
            .insert(0, new Seq(), 0, 1).delete(0, 2).replace(0, 1, "r");
        int r = sb.substring(1, 3).length() + sb.subSequence(0, 2).length() * 10 + new StringBuilder((CharSequence) new Seq()).length() * 100;
        int bounds = 0;
        try { sb.delete(-1, 2); } catch (StringIndexOutOfBoundsException e) { bounds = 1000; }
        StringBuffer buf = untracked(new StringBuffer("abc"));
        buf.append(new Seq()).insert(0, new char[] { 'z' }).delete(0, 1);
        return r + bounds + buf.length() * 10000 + new StringBuffer((CharSequence) new Seq()).length() * 100000 + Seq.calls * 1000000;
    }

    static final class Localized extends RuntimeException {
        static int calls = 0;
        Localized() { super("m"); }
        @Override public String getMessage() { calls++; return "message"; }
    }

    public static int moreSummaries() {
        Localized.calls = 0;
        int r = Math.clamp(5L, 1, 3) + (int) Math.clamp(7.5, 0.0, 2.0) * 10 + (int) Math.clamp(2.5f, 0f, 1f) * 100 + (int) Math.clamp(9L, 0L, 4L) * 1000;
        int bad = 0;
        try { Math.clamp(1L, 3, 2); } catch (IllegalArgumentException e) { bad = 10000; }
        r += new Localized().getLocalizedMessage().length() * 100000;
        return r + bad + Localized.calls * 10;
    }

    public static int simpleEntries() {
        Map.Entry<Item, Item> e = new AbstractMap.SimpleEntry<>(new Item(1), new Item(2));
        Map.Entry<Item, Item> f = new AbstractMap.SimpleImmutableEntry<>(new Item(3), new Item(4));
        Map.Entry<Item, Item> g = new AbstractMap.SimpleEntry<>(f);
        Map.Entry<Item, Item> h = new AbstractMap.SimpleImmutableEntry<>(e);
        int unsupported = 0;
        try { h.setValue(new Item(5)); } catch (UnsupportedOperationException x) { unsupported = 1; }
        return e.toString().length() + f.toString().length() * 10 + e.getValue().value() * 100 + g.getKey().value() * 1000
            + h.getValue().value() * 10000 + (g.equals(f) ? 100000 : 0) + (h.hashCode() == e.hashCode() ? 1000000 : 0) + unsupported * 10000000;
    }

    public static int atomicsAndPhantoms() {
        java.util.concurrent.atomic.AtomicInteger i = new java.util.concurrent.atomic.AtomicInteger(1);
        java.util.concurrent.atomic.AtomicLong l = new java.util.concurrent.atomic.AtomicLong(2);
        java.util.concurrent.atomic.AtomicReference<Item> ref = new java.util.concurrent.atomic.AtomicReference<>(new Item(3));
        int r = i.compareAndExchange(1, 5) + (int) l.compareAndExchange(9, 6) * 10 + ref.compareAndExchange(null, new Item(4)).value() * 100;
        Item referent = new Item(7);
        java.lang.ref.PhantomReference<Item> phantom = new java.lang.ref.PhantomReference<>(referent, new java.lang.ref.ReferenceQueue<>());
        return r + (phantom.refersTo(referent) ? 1000 : 0) + (phantom.get() == null ? 10000 : 0) + i.get() * 100000 + referent.value();
    }

    // the objects of the program that an AtomicReference holds, and the functions that update it
    @SuppressWarnings("deprecation")
    public static int atomicReferences() {
        java.util.concurrent.atomic.AtomicReference<Item> ref = new java.util.concurrent.atomic.AtomicReference<>();
        int r = ref.get() == null ? 1 : 0;
        ref.set(new Item(2));
        r += ref.getPlain().value() + ref.getOpaque().value() + ref.getAcquire().value();
        ref.lazySet(new Item(3));
        ref.setPlain(new Item(4));
        ref.setOpaque(new Item(5));
        ref.setRelease(new Item(6));
        Item six = ref.get();
        r += (ref.compareAndSet(six, new Item(7)) ? 10 : 0) + (ref.weakCompareAndSet(six, new Item(70)) ? 1000 : 0);
        Item seven = ref.get();
        r += (ref.weakCompareAndSetPlain(seven, new Item(8)) ? 10 : 0);
        Item eight = ref.get();
        r += (ref.weakCompareAndSetVolatile(eight, new Item(9)) ? 10 : 0);
        Item nine = ref.get();
        r += (ref.weakCompareAndSetAcquire(nine, new Item(10)) ? 10 : 0);
        Item ten = ref.get();
        r += (ref.weakCompareAndSetRelease(ten, new Item(11)) ? 10 : 0);
        r += ref.compareAndExchange(null, new Item(12)).value() + ref.compareAndExchangeAcquire(ref.get(), new Item(13)).value()
            + ref.compareAndExchangeRelease(ref.get(), new Item(14)).value() + ref.getAndSet(new Item(15)).value();
        r += ref.getAndUpdate(i -> new Item(i.value() + 1)).value() + ref.updateAndGet(i -> new Item(i.value() * 2)).value()
            + ref.getAndAccumulate(new Item(1), (a, b) -> new Item(a.value() + b.value())).value()
            + ref.accumulateAndGet(new Item(2), (a, b) -> new Item(a.value() - b.value())).value();
        java.util.concurrent.atomic.AtomicReference<Item> held = new java.util.concurrent.atomic.AtomicReference<>(new Item(5));
        return r * 10 + held.get().value() + ref.toString().length() * 100000;
    }

    // an error of the file system that has no exception of its own: the message is the description of the error
    public static int fileSystemErrors() throws java.io.IOException {
        java.nio.file.Path dir = scratch("errors");
        java.nio.file.Files.createDirectories(dir);
        int r = 0;
        try { java.nio.file.Files.newByteChannel(dir, java.nio.file.StandardOpenOption.WRITE).close(); }
        catch (java.nio.file.FileSystemException e) { r = e.getReason() != null ? 1 : 2; }
        java.nio.file.Files.delete(dir);
        return r;
    }
}
