package sturdy.language.bytecode.programs;

import java.util.*;

// Targets of JDKModelsTest: every public static method without parameters tests the model of one library method
// (analyses.AbstractJDKModels). The methods store objects of the program (Item) in a library data structure, get them back
// and call a method of the program on them, whose result they return.
public class JDKModelTargets {
    static final class Item implements Comparable<Item>, Cloneable {
        final int value;
        static int hashCalls = 0;
        static int compareCalls = 0;

        Item(int value) { this.value = value; }

        int value() { return value; }

        @Override public int hashCode() { hashCalls++; return value; }

        @Override public boolean equals(Object o) { return o instanceof Item && ((Item) o).value == value; }

        @Override public int compareTo(Item o) { compareCalls++; return Integer.compare(value, o.value); }

        @Override public Item clone() {
            try { return (Item) super.clone(); } catch (CloneNotSupportedException e) { throw new AssertionError(e); }
        }
    }

    static final class Plain {
        int value = 4;
        Object copy() throws CloneNotSupportedException { return super.clone(); }
    }

    static final class ByValue implements Comparator<Item> {
        int calls = 0;
        @Override public int compare(Item a, Item b) { calls++; return Integer.compare(b.value, a.value); }
    }

    // -------------------------------------------------------------------------------------------------------------
    // strings and string builders (the prefix/suffix patterns of computed strings)

    static final class Named {
        final String name;
        Named(String name) { this.name = name; }
        @Override public String toString() { return "Named(" + name + ")"; }
    }

    static final class NullName {
        @Override public String toString() { return null; }
    }

    static int zero = 0;

    static String opaque(String reversed) { return new StringBuilder(reversed).reverse().toString(); }

    public static int stringBuilderChain() {
        String s = new StringBuilder().append("a").append(1).append('c').append(true).append(2L).append(1.5f).append(2.5)
            .append(new Named("n")).append((Object) null).append((String) null).toString();
        return s.equals("a1ctrue21.52.5Named(n)nullnull") ? s.length() : -1;
    }
    // a reference to an earlier version of the builder sees the later appends
    public static int stringBuilderAliases() {
        StringBuilder sb = new StringBuilder("x");
        StringBuilder sb2 = sb.append("y");
        sb.append("z");
        StringBuilder sb3 = sb2.append("w");
        return sb2.toString().length() * 100 + sb.length() * 10 + (sb3.toString().equals("xyzw") ? 1 : 0);
    }
    public static int stringBuilderLoop() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 5; i++) sb.append(i).append(',');
        return sb.toString().startsWith("0,1") ? sb.length() : -1;
    }
    // the methods without a model make the content unknown
    public static int stringBuilderUnmodeled() {
        StringBuilder sb = new StringBuilder("abc");
        sb.insert(0, "z").reverse();
        return sb.toString().equals("cbaz") ? 1 : 0;
    }
    static void appendTwice(StringBuilder sb, String s) { sb.append(s); sb.append(s); }
    public static int stringBuilderInMethod() {
        StringBuilder sb = new StringBuilder();
        appendTwice(sb, "q");
        return sb.toString().equals("qq") ? 1 : 0;
    }
    public static int stringBuilderOfBuilder() {
        StringBuilder inner = new StringBuilder("in");
        StringBuilder outer = new StringBuilder().append((Object) inner);
        inner.append("ner");
        return outer.toString().equals("in") && String.valueOf(inner).equals("inner") ? 1 : 0;
    }
    public static int stringBuilderNegativeCapacity() {
        try { return new StringBuilder(zero - 1).length(); } catch (NegativeArraySizeException e) { return -1; }
    }
    public static int stringBufferChain() { return new StringBuffer("p").append(3).append(opaque("q")).toString().equals("p3q") ? 1 : 0; }
    public static int stringConcat() {
        String a = "ab".concat(String.valueOf(7));
        return a.substring(1).equals("b7") && a.substring(0, 2).equals("ab") && !a.isEmpty() ? a.length() : -1;
    }
    public static int stringConcatOperator() {
        String s = "n=" + zero + "!" + new Named("k") + 'c' + true;
        return s.endsWith(")ctrue") ? s.length() : -1;
    }
    public static int stringConcatUnknown() {
        String s = "pre" + opaque("dim") + "post";
        return (s.startsWith("pre") ? 1 : 0) + (s.endsWith("post") ? 2 : 0) + (s.equals("premidpost") ? 4 : 0) + (s.equals("other") ? 8 : 0);
    }
    public static int stringValueOf() {
        Object o = null;
        return (String.valueOf(o).equals("null") ? 1 : 0) + (String.valueOf(new Named("v")).equals("Named(v)") ? 2 : 0) +
            (String.valueOf(Integer.valueOf(12)).equals("12") ? 4 : 0) + (String.valueOf(int.class).equals("int") ? 8 : 0) +
            (String.valueOf(new NullName()) == null ? 16 : 0) + (String.valueOf('x').equals("x") ? 32 : 0);
    }
    public static int objectToString() {
        return (new Plain().toString().startsWith("sturdy.language.bytecode.programs.JDKModelTargets$Plain@") ? 1 : 0) +
            (new int[0].toString().startsWith("[I@") ? 2 : 0) + (new Item(3).toString().startsWith("sturdy.") ? 4 : 0);
    }
    public static int stringSwitch() {
        String s = "k" + zero;
        switch (s) {
            case "k0": return 1;
            case "k1": return 2;
            default: return 3;
        }
    }
    public static int stringSubstringOutOfBounds() {
        try { return "abc".substring(zero + 4).length(); } catch (StringIndexOutOfBoundsException e) { return -1; }
    }
    public static int stringSubstringOfUnknown() {
        String s = "prefix" + opaque("x");
        return s.substring(3).startsWith("fix") && s.substring(0, 3).equals("pre") ? s.substring(7).length() : -1;
    }
    public static int stringIdentity() {
        String a = "lit";
        String b = a.concat("");
        String c = "li".concat("t");
        return (a == b ? 1 : 0) + (a == c ? 2 : 0) + (b.toString() == b ? 4 : 0) + (c.intern() == a ? 8 : 0);
    }
    public static int stringHashCode() { return ("h" + zero).hashCode(); }
    public static int stringEqualsOther() { return ("x" + zero).equals(new Named("x0")) ? 1 : 0; }

    // -------------------------------------------------------------------------------------------------------------
    // Object.clone

    public static int cloneObjectArray() {
        Item[] items = { new Item(1), new Item(2) };
        Item[] copy = items.clone();
        return copy[1].value() + copy.length;
    }

    public static int cloneIntArray() {
        int[] a = { 3, 4, 5 };
        int[] b = a.clone();
        b[0] = 7;
        return a[0] + b[0] + b.length;
    }

    public static int cloneObject() {
        Item copy = new Item(6).clone();
        return copy.value();
    }

    public static int cloneNotCloneable() {
        try {
            new Plain().copy();
            return 0;
        } catch (CloneNotSupportedException e) {
            return 1;
        }
    }

    public static int cloneList() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(8));
        @SuppressWarnings("unchecked") ArrayList<Item> copy = (ArrayList<Item>) list.clone();
        return copy.get(0).value();
    }

    // -------------------------------------------------------------------------------------------------------------
    // constructors

    public static int listFromCollection() {
        List<Item> source = new ArrayList<>();
        source.add(new Item(2));
        List<Item> copy = new LinkedList<>(source);
        return copy.get(0).value();
    }

    public static int mapFromMap() {
        Map<String, Item> source = new HashMap<>();
        source.put("a", new Item(3));
        Map<String, Item> copy = new TreeMap<>(source);
        return copy.get("a").value();
    }

    public static int negativeCapacity() {
        try {
            new ArrayList<Item>(-1);
            return 0;
        } catch (IllegalArgumentException e) {
            return 1;
        }
    }

    public static int treeSetWithComparator() {
        ByValue cmp = new ByValue();
        TreeSet<Item> set = new TreeSet<>(cmp);
        set.add(new Item(1));
        set.add(new Item(2));
        return set.first().value() * 10 + (cmp.calls > 0 ? 1 : 0);
    }

    // -------------------------------------------------------------------------------------------------------------
    // collections

    public static int listAddGet() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(5));
        return list.get(0).value();
    }

    public static int listAddAtIndex() {
        List<Item> list = new ArrayList<>();
        list.add(0, new Item(5));
        list.add(0, new Item(6));
        return list.get(1).value();
    }

    public static int listSet() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        Item old = list.set(0, new Item(2));
        return old.value() * 10 + list.get(0).value();
    }

    public static int listGetOutOfBounds() {
        List<Item> list = new ArrayList<>();
        try {
            return list.get(0).value();
        } catch (IndexOutOfBoundsException e) {
            return -1;
        }
    }

    public static int listRemoveIndex() {
        List<Item> list = new LinkedList<>();
        list.add(new Item(4));
        return list.remove(0).value();
    }

    public static int listAddAll() {
        List<Item> a = new ArrayList<>();
        a.add(new Item(7));
        List<Item> b = new ArrayList<>();
        b.addAll(a);
        return b.get(0).value();
    }

    public static int listIterator() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.add(new Item(2));
        int sum = 0;
        for (Item i : list) sum += i.value();
        return sum;
    }

    public static int listIteratorNextOnEmpty() {
        Iterator<Item> it = new ArrayList<Item>().iterator();
        try {
            return it.next().value();
        } catch (NoSuchElementException e) {
            return -1;
        }
    }

    public static int listListIteratorSet() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        ListIterator<Item> it = list.listIterator();
        it.next();
        it.set(new Item(9));
        return list.get(0).value();
    }

    public static int listIteratorRemove() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.add(new Item(2));
        Iterator<Item> it = list.iterator();
        it.next();
        it.remove();
        return list.get(0).value() + list.size();
    }

    public static int listSubList() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.add(new Item(2));
        return list.subList(1, 2).get(0).value();
    }

    public static int listContainsIndexOf() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(3));
        return (list.contains(new Item(3)) ? 10 : 0) + list.indexOf(new Item(3));
    }

    public static int listRemoveObject() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(3));
        list.add(new Item(4));
        list.remove(new Item(3));
        return list.get(0).value();
    }

    public static int listToArray() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(5));
        Object[] a = list.toArray();
        return ((Item) a[0]).value() + a.length;
    }

    public static int listToTypedArray() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(5));
        Item[] a = list.toArray(new Item[0]);
        return a[0].value() + a.length;
    }

    public static int listToTypedArrayInPlace() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(5));
        Item[] target = new Item[2];
        Item[] a = list.toArray(target);
        return a[0].value() + (a == target ? 10 : 0);
    }

    public static int listSizeClear() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        int size = list.size();
        list.clear();
        return size * 10 + (list.isEmpty() ? 1 : 0);
    }

    public static int linkedListDeque() {
        LinkedList<Item> list = new LinkedList<>();
        list.addFirst(new Item(1));
        list.addLast(new Item(2));
        return list.getFirst().value() * 10 + list.removeLast().value();
    }

    public static int dequeEmptyGetFirst() {
        LinkedList<Item> list = new LinkedList<>();
        try {
            return list.getFirst().value();
        } catch (NoSuchElementException e) {
            return -1;
        }
    }

    public static int arrayDequePushPop() {
        Deque<Item> deque = new ArrayDeque<>();
        deque.push(new Item(1));
        deque.push(new Item(2));
        return deque.pop().value() * 10 + deque.peek().value();
    }

    public static int queueOfferPoll() {
        Queue<Item> queue = new LinkedList<>();
        queue.offer(new Item(3));
        Item first = queue.poll();
        Item none = queue.poll();
        return first.value() + (none == null ? 10 : 0);
    }

    public static int priorityQueue() {
        PriorityQueue<Item> queue = new PriorityQueue<>();
        queue.add(new Item(3));
        queue.add(new Item(1));
        return queue.poll().value() * 10 + (Item.compareCalls > 0 ? 1 : 0);
    }

    public static int stackPushPop() {
        Stack<Item> stack = new Stack<>();
        stack.push(new Item(1));
        stack.push(new Item(2));
        return stack.pop().value() * 10 + stack.peek().value();
    }

    public static int stackEmptyPop() {
        Stack<Item> stack = new Stack<>();
        try {
            return stack.pop().value();
        } catch (EmptyStackException e) {
            return -1;
        }
    }

    public static int vectorElements() {
        Vector<Item> vector = new Vector<>();
        vector.addElement(new Item(2));
        vector.insertElementAt(new Item(1), 0);
        Enumeration<Item> e = vector.elements();
        int sum = vector.elementAt(1).value() * 10 + vector.firstElement().value();
        while (e.hasMoreElements()) sum += e.nextElement().value() * 100;
        return sum;
    }

    public static int hashSetAddContains() {
        Set<Item> set = new HashSet<>();
        Item.hashCalls = 0;
        set.add(new Item(4));
        boolean contains = set.contains(new Item(4));
        return (contains ? 10 : 0) + (Item.hashCalls > 0 ? 1 : 0);
    }

    public static int hashSetIterator() {
        Set<Item> set = new LinkedHashSet<>();
        set.add(new Item(4));
        return set.iterator().next().value();
    }

    public static int treeSetFirstLast() {
        TreeSet<Item> set = new TreeSet<>();
        set.add(new Item(4));
        set.add(new Item(2));
        return set.first().value() * 10 + set.last().value();
    }

    public static int treeSetFloorCeiling() {
        TreeSet<Item> set = new TreeSet<>();
        set.add(new Item(4));
        Item floor = set.floor(new Item(5));
        Item ceiling = set.ceiling(new Item(5));
        return floor.value() + (ceiling == null ? 10 : 0);
    }

    public static int treeSetAddNull() {
        TreeSet<Item> set = new TreeSet<>();
        try {
            set.add(null);
            return 0;
        } catch (NullPointerException e) {
            return 1;
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // maps

    public static int mapPutGet() {
        Map<String, Item> map = new HashMap<>();
        map.put("a", new Item(5));
        return map.get("a").value();
    }

    public static int mapPutReturnsOld() {
        Map<String, Item> map = new HashMap<>();
        Item first = map.put("a", new Item(1));
        Item old = map.put("a", new Item(2));
        return (first == null ? 10 : 0) + old.value();
    }

    public static int mapGetMissing() {
        Map<String, Item> map = new HashMap<>();
        map.put("a", new Item(1));
        return map.get("b") == null ? 1 : 0;
    }

    public static int mapProgramKeys() {
        Map<Item, Item> map = new HashMap<>();
        Item.hashCalls = 0;
        map.put(new Item(1), new Item(2));
        return map.get(new Item(1)).value() * 10 + (Item.hashCalls >= 2 ? 1 : 0);
    }

    public static int mapGetOrDefault() {
        Map<String, Item> map = new HashMap<>();
        return map.getOrDefault("a", new Item(3)).value();
    }

    public static int mapPutIfAbsentRemove() {
        Map<String, Item> map = new HashMap<>();
        map.putIfAbsent("a", new Item(3));
        return map.remove("a").value() + (map.containsKey("a") ? 10 : 0);
    }

    public static int mapContainsValue() {
        Map<String, Item> map = new HashMap<>();
        map.put("a", new Item(3));
        return map.containsValue(new Item(3)) ? 1 : 0;
    }

    public static int mapPutAll() {
        Map<String, Item> a = new HashMap<>();
        a.put("a", new Item(3));
        Map<String, Item> b = new LinkedHashMap<>();
        b.putAll(a);
        return b.get("a").value();
    }

    public static int mapKeySet() {
        Map<Item, String> map = new HashMap<>();
        map.put(new Item(6), "a");
        int sum = 0;
        for (Item k : map.keySet()) sum += k.value();
        return sum;
    }

    public static int mapValues() {
        Map<String, Item> map = new HashMap<>();
        map.put("a", new Item(6));
        int sum = 0;
        for (Item v : map.values()) sum += v.value();
        return sum;
    }

    public static int mapEntrySet() {
        Map<Item, Item> map = new HashMap<>();
        map.put(new Item(1), new Item(2));
        int sum = 0;
        for (Map.Entry<Item, Item> e : map.entrySet()) sum += e.getKey().value() * 10 + e.getValue().value();
        return sum;
    }

    public static int mapEntrySetValue() {
        Map<String, Item> map = new HashMap<>();
        map.put("a", new Item(1));
        for (Map.Entry<String, Item> e : map.entrySet()) e.setValue(new Item(7));
        return map.get("a").value();
    }

    public static int treeMapFirstLastKey() {
        TreeMap<Item, String> map = new TreeMap<>();
        map.put(new Item(3), "a");
        map.put(new Item(1), "b");
        return map.firstKey().value() * 10 + map.lastKey().value();
    }

    public static int treeMapFloorEntry() {
        TreeMap<Item, Item> map = new TreeMap<>();
        map.put(new Item(3), new Item(4));
        Map.Entry<Item, Item> e = map.floorEntry(new Item(5));
        return e.getKey().value() * 10 + e.getValue().value();
    }

    public static int treeMapNullKey() {
        TreeMap<String, Item> map = new TreeMap<>();
        try {
            map.put(null, new Item(1));
            return 0;
        } catch (NullPointerException e) {
            return 1;
        }
    }

    public static int treeMapHeadMap() {
        TreeMap<Item, Item> map = new TreeMap<>();
        map.put(new Item(1), new Item(2));
        map.put(new Item(5), new Item(6));
        return map.headMap(new Item(3)).values().iterator().next().value();
    }

    public static int hashtableNullValue() {
        Hashtable<String, Item> table = new Hashtable<>();
        try {
            table.put("a", null);
            return 0;
        } catch (NullPointerException e) {
            return 1;
        }
    }

    public static int hashtableKeysElements() {
        Hashtable<Item, Item> table = new Hashtable<>();
        table.put(new Item(1), new Item(2));
        return table.keys().nextElement().value() * 10 + table.elements().nextElement().value();
    }

    // -------------------------------------------------------------------------------------------------------------
    // static methods

    public static int arraysAsList() {
        Item[] items = { new Item(1), new Item(2) };
        List<Item> list = Arrays.asList(items);
        list.set(0, new Item(9));
        return list.get(1).value() * 10 + items[0].value();
    }

    public static int arraysAsListAdd() {
        List<Item> list = Arrays.asList(new Item(1));
        try {
            list.add(new Item(2));
            return 0;
        } catch (UnsupportedOperationException e) {
            return 1;
        }
    }

    public static int unmodifiableList() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(2));
        return java.util.Collections.unmodifiableList(list).get(0).value();
    }

    public static int unmodifiableMap() {
        Map<String, Item> map = new HashMap<>();
        map.put("a", new Item(2));
        return java.util.Collections.unmodifiableMap(map).get("a").value();
    }

    public static int synchronizedList() {
        List<Item> list = java.util.Collections.synchronizedList(new ArrayList<>());
        list.add(new Item(2));
        return list.get(0).value();
    }

    public static int singletons() {
        return java.util.Collections.singletonList(new Item(1)).get(0).value() * 100 +
            java.util.Collections.singleton(new Item(2)).iterator().next().value() * 10 +
            java.util.Collections.singletonMap("a", new Item(3)).get("a").value();
    }

    public static int emptyCollections() {
        return java.util.Collections.<Item>emptyList().size() + java.util.Collections.<Item>emptySet().size() + java.util.Collections.emptyMap().size();
    }

    public static int collectionsAddAll() {
        List<Item> list = new ArrayList<>();
        java.util.Collections.addAll(list, new Item(1), new Item(2));
        return list.get(1).value();
    }

    public static int collectionsSort() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(2));
        list.add(new Item(1));
        Item.compareCalls = 0;
        java.util.Collections.sort(list);
        return list.get(0).value() * 10 + (Item.compareCalls > 0 ? 1 : 0);
    }

    public static int collectionsSortComparator() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.add(new Item(2));
        ByValue cmp = new ByValue();
        java.util.Collections.sort(list, cmp);
        return list.get(0).value() * 10 + (cmp.calls > 0 ? 1 : 0);
    }

    public static int collectionsMax() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(2));
        list.add(new Item(5));
        return java.util.Collections.max(list).value();
    }

    public static int collectionsReverse() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(2));
        list.add(new Item(5));
        java.util.Collections.reverse(list);
        return list.get(0).value();
    }

    // the elements of a list of different types: a checkcast only lets the arrays through
    public static int heterogeneousListCast() {
        List<Object> list = new ArrayList<>();
        list.add(new Object[] { new Item(2) });
        list.add(new Item(1));
        Object[] a = (Object[]) list.get(0);
        return a.length * 10 + ((Item) a[0]).value();
    }

    // -------------------------------------------------------------------------------------------------------------
    // ThreadLocal

    public static int threadLocalSetGet() {
        ThreadLocal<Item> local = new ThreadLocal<>();
        Item none = local.get();
        local.set(new Item(4));
        return local.get().value() + (none == null ? 10 : 0);
    }

    // the pattern of Gson: a thread local whose initial value is created by the program
    public static int threadLocalInitialValue() {
        ThreadLocal<Map<String, Item>> local = new ThreadLocal<Map<String, Item>>() {
            @Override protected Map<String, Item> initialValue() { return new HashMap<>(); }
        };
        local.get().put("a", new Item(5));
        return local.get().get("a").value();
    }

    public static int threadLocalWithInitial() {
        ThreadLocal<Item> local = ThreadLocal.withInitial(() -> new Item(6));
        return local.get().value();
    }

    // -------------------------------------------------------------------------------------------------------------
    // java.lang.ref.Reference (the JVM may clear weak references at any time, but not while the referent is reachable)

    public static int weakReference() {
        Item item = new Item(3);
        java.lang.ref.WeakReference<Item> ref = new java.lang.ref.WeakReference<>(item);
        int result = ref.get().value() + (ref.refersTo(item) ? 10 : 0);
        ref.clear();
        result += ref.get() == null ? 100 : 0;
        java.lang.ref.Reference.reachabilityFence(item);
        return result;
    }

    static final class Cache extends java.lang.ref.SoftReference<Item> {
        Cache(Item item) { super(item); }
    }

    public static int softReferenceSubclass() {
        Item item = new Item(4);
        Cache cache = new Cache(item);
        int result = cache.get().value();
        java.lang.ref.Reference.reachabilityFence(item);
        return result;
    }

    // -------------------------------------------------------------------------------------------------------------
    // library methods write the fields that library classes declare in objects of the program

    static final class Wrapper extends java.io.FilterInputStream {
        Wrapper(java.io.InputStream in) { super(in); }
        java.io.InputStream inner() { return in; }
    }

    public static int libraryConstructorWritesInheritedField() {
        Wrapper w = new Wrapper(new java.io.ByteArrayInputStream(new byte[1]));
        return w.inner() != null ? 1 : 0;
    }

    // the program reads the public fields of a library object that the library methods write
    public static int libraryMethodWritesFieldOfLibraryObject() throws java.io.IOException {
        java.io.StreamTokenizer st = new java.io.StreamTokenizer(new java.io.StringReader("word"));
        st.nextToken();
        return st.ttype == java.io.StreamTokenizer.TT_WORD ? 1 : 0;
    }

    // a library method without a model may throw the exceptions that it declares
    public static int libraryMethodThrowsDeclaredException() {
        try {
            new java.net.URI("a b");
            return 0;
        } catch (java.net.URISyntaxException e) {
            return 1;
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // arrays

    public static int arraycopyObjects() {
        Item[] items = { new Item(1), new Item(2) };
        Item[] larger = new Item[4];
        System.arraycopy(items, 0, larger, 1, 2);
        return larger[2].value() + (larger[0] == null ? 10 : 0);
    }

    public static int arraycopyInts() {
        int[] a = { 3, 4 };
        int[] b = new int[2];
        System.arraycopy(a, 0, b, 0, 2);
        return b[1];
    }

    public static int arraycopyOutOfBounds() {
        int[] a = { 3, 4 };
        try {
            System.arraycopy(a, 1, new int[2], 0, 2);
            return 0;
        } catch (ArrayIndexOutOfBoundsException e) {
            return 1;
        }
    }

    public static int arraycopyStoreException() {
        Object[] a = { "a" };
        try {
            System.arraycopy(a, 0, new Item[1], 0, 1);
            return 0;
        } catch (ArrayStoreException e) {
            return 1;
        }
    }

    public static int stringGetChars() {
        char[] buf = new char[3];
        "abc".getChars(0, 3, buf, 0);
        return buf[1];
    }

    public static int arraysFill() {
        Item[] items = new Item[2];
        java.util.Arrays.fill(items, new Item(3));
        return items[1].value();
    }

    public static int arraysFillRange() {
        int[] a = new int[3];
        java.util.Arrays.fill(a, 1, 3, 7);
        return a[0] * 10 + a[2];
    }

    // InputStream.read has no model: the analysis must not conclude that the array still contains zeros
    public static int unmodeledMethodWritesArray() {
        byte[] buf = new byte[1];
        int n = new java.io.ByteArrayInputStream(new byte[] { 5 }).read(buf, 0, 1);
        return buf[0] * 10 + n;
    }

    // -------------------------------------------------------------------------------------------------------------
    // unmodeled library methods make the contents of collections unknown

    public static int unknownCollectionAddedToKnownOne() {
        List<Item> list = new ArrayList<>();
        list.addAll(java.util.Collections.nCopies(1, new Item(5)));
        return list.size();
    }

    // java.util.Collections.fill has no model: the analysis must not conclude that the list only contains the first item
    public static int collectionPassedToUnmodeledMethod() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(3));
        Item other = new Item(7);
        java.util.Collections.fill(list, other);
        return list.get(0) == other ? 1 : 0;
    }

    // hasNext of the iterators of HashMap (HashMap$KeyIterator, ...) is declared by HashMap$HashIterator, which does
    // not implement Iterator: the model of Iterator.hasNext applies, the contents of the set do not become unknown
    public static Object hashSetIteratorHasNext() {
        Set<Item> set = new HashSet<>();
        set.add(new Item(1));
        Iterator<Item> it = set.iterator();
        return it.hasNext() ? it.next() : new Item(2);
    }

    public interface Tally { int count(Object o); }

    static final class ItemTally implements Tally {
        public int count(Object o) { return 0; }
    }

    static Object either(boolean first, Object a, Object b) { return first ? a : b; }

    // a view of the contents of a collection (an iterator of the JDK) is not an instance of an interface of the
    // program: the cast removes it, so count is not called on it and the contents of the list do not become unknown
    public static Object viewCastToProgramInterface() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        Object o = either(System.nanoTime() > 0, new ItemTally(), list.iterator());
        ((Tally) o).count(list);
        return list.get(0);
    }

    public static Object nCopiesElement() {
        return java.util.Collections.nCopies(3, new Item(1)).get(0);
    }

    public static Object maxWithComparator() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return java.util.Collections.max(list, (a, b) -> 0);
    }

    // creating a stream of a list does not change the list
    public static Object streamKeepsContents() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.stream();
        return list.get(0);
    }

    // streams, optionals and collectors (analyses.AbstractJDKModels, streams)
    public static Object streamFilterMap() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.stream().filter(i -> i != null).map(i -> new Item(2)).findFirst().get();
    }

    public static Object streamCollectToList() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        List<Item> copy = list.stream().sorted().collect(java.util.stream.Collectors.toList());
        return copy.get(0);
    }

    public static Object streamGroupingBy() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        Map<String, List<Item>> groups = list.stream().collect(java.util.stream.Collectors.groupingBy(i -> "k"));
        return groups.get("k").get(0);
    }

    public static Object streamOfElements() {
        return java.util.stream.Stream.of(new Item(1), new Item(2)).collect(java.util.stream.Collectors.toSet()).iterator().next();
    }

    public static Object optionalOrElse() {
        return Optional.of(new Item(1)).orElse(new Item(2));
    }

    public static Object booleanTrue() {
        return Boolean.TRUE;
    }

    public static Object bigDecimalSum() {
        return java.math.BigDecimal.ZERO.add(java.math.BigDecimal.ONE);
    }

    public static Object treeMapComparator() {
        Comparator<Item> c = (a, b) -> 0;
        TreeMap<Item, Item> map = new TreeMap<>(c);
        return map.comparator();
    }

    // the remaining operations of the models of streams, optionals and collectors (ModelCoverageTest)
    private static List<Item> items() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list;
    }

    public static Object streamIntermediate() {
        return items().parallelStream().takeWhile(i -> true).dropWhile(i -> false).distinct()
            .sorted((a, b) -> 0).peek(i -> {}).limit(5).skip(0).unordered().parallel().sequential()
            .flatMap(i -> java.util.stream.Stream.of(i)).findAny().orElse(null);
    }

    public static Object streamTerminal() {
        java.util.stream.Stream<Item> s = items().stream();
        s.forEach(i -> {});
        items().stream().forEachOrdered(i -> {});
        Object[] a = items().stream().toArray();
        Item[] b = items().stream().toArray(Item[]::new);
        Object c = items().stream().min((x, y) -> 0).get();
        Object d = items().stream().max((x, y) -> 0).get();
        Object e = items().stream().reduce((x, y) -> x).get();
        Object f = items().stream().reduce(new Item(4), (x, y) -> x);
        boolean g = items().stream().anyMatch(i -> true) && items().stream().allMatch(i -> true) && items().stream().noneMatch(i -> false);
        long h = items().stream().count();
        Object i0 = items().stream().iterator().next();
        java.util.stream.Stream<Item> t = items().stream();
        t.close();
        List<Item> l = items().stream().toList();
        return List.of(a, b, c, d, e, f, g, h, i0, l);
    }

    public static Object streamFactories() {
        Object a = java.util.stream.Stream.of(new Item(1)).findFirst().get();
        Object b = java.util.stream.Stream.ofNullable(new Item(2)).count();
        Object c = Arrays.stream(new Item[] { new Item(3) }).findFirst().get();
        Object d = java.util.stream.Stream.concat(java.util.stream.Stream.empty(), java.util.stream.Stream.of(new Item(4))).count();
        return List.of(a, b, c, d);
    }

    public static Object primitiveStreams() {
        long a = java.util.stream.IntStream.range(0, 2).boxed().count();
        long b = java.util.stream.IntStream.rangeClosed(0, 2).mapToObj(i -> new Item(i)).count();
        long c = java.util.stream.LongStream.range(0, 2).filter(i -> true).map(i -> i).count();
        long d = java.util.stream.LongStream.rangeClosed(0, 2).boxed().count();
        java.util.stream.IntStream.range(0, 2).forEach(i -> {});
        boolean e = java.util.stream.IntStream.range(0, 2).anyMatch(i -> true) && java.util.stream.IntStream.range(0, 2).allMatch(i -> true)
            && java.util.stream.IntStream.range(0, 2).noneMatch(i -> false);
        long f = items().stream().mapToInt(i -> 1).count() + items().stream().mapToLong(i -> 1).count();
        double g = items().stream().mapToDouble(i -> 1.0).mapToObj(x -> new Item(5)).count();
        long h = java.util.stream.LongStream.range(0, 2).mapToObj(x -> new Item(6)).count();
        items().stream().mapToLong(i -> 1).forEach(x -> {});
        items().stream().mapToDouble(i -> 1.0).forEach(x -> {});
        boolean i = items().stream().mapToLong(i0 -> 1).anyMatch(x -> true) && items().stream().mapToLong(i0 -> 1).allMatch(x -> true)
            && items().stream().mapToLong(i0 -> 1).noneMatch(x -> false)
            && items().stream().mapToDouble(i0 -> 1).anyMatch(x -> true) && items().stream().mapToDouble(i0 -> 1).allMatch(x -> true)
            && items().stream().mapToDouble(i0 -> 1).noneMatch(x -> false);
        long j = items().stream().mapToInt(i0 -> 1).filter(x -> true).map(x -> x).count()
            + items().stream().mapToDouble(i0 -> 1).filter(x -> true).map(x -> x).boxed().count();
        return List.of(a, b, c, d, e, f, g, h, i, j);
    }

    public static Object collectors() {
        java.util.function.Function<Item, Item> id = x -> x;
        java.util.function.BinaryOperator<Item> first = (x, y) -> x;
        return List.of(
            items().stream().collect(java.util.stream.Collectors.toUnmodifiableList()),
            items().stream().collect(java.util.stream.Collectors.toUnmodifiableSet()),
            items().stream().collect(java.util.stream.Collectors.toCollection(ArrayList::new)),
            items().stream().map(x -> "a").collect(java.util.stream.Collectors.joining()),
            items().stream().map(x -> "a").collect(java.util.stream.Collectors.joining(",")),
            items().stream().map(x -> "a").collect(java.util.stream.Collectors.joining(",", "[", "]")),
            items().stream().collect(java.util.stream.Collectors.toMap(id, id)),
            items().stream().collect(java.util.stream.Collectors.toMap(id, id, first)),
            items().stream().collect(java.util.stream.Collectors.toMap(id, id, first, HashMap::new)),
            items().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(id, id)),
            items().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(id, id, first)),
            items().stream().collect(java.util.stream.Collectors.toConcurrentMap(id, id)),
            items().stream().collect(java.util.stream.Collectors.toConcurrentMap(id, id, first)),
            items().stream().collect(java.util.stream.Collectors.groupingBy(id, java.util.stream.Collectors.toSet())),
            items().stream().collect(java.util.stream.Collectors.groupingBy(id, TreeMap::new, java.util.stream.Collectors.toSet())),
            items().stream().collect(java.util.stream.Collectors.groupingByConcurrent(id)),
            items().stream().collect(java.util.stream.Collectors.groupingByConcurrent(id, java.util.stream.Collectors.toSet())),
            items().stream().collect(java.util.stream.Collectors.partitioningBy(x -> true)),
            items().stream().collect(java.util.stream.Collectors.partitioningBy(x -> true, java.util.stream.Collectors.toSet())),
            items().stream().collect(java.util.stream.Collectors.mapping(id, java.util.stream.Collectors.toList())),
            items().stream().collect(java.util.stream.Collectors.counting()));
    }

    public static Object optionals() {
        Optional<Item> o = Optional.ofNullable(new Item(1));
        Optional<Item> e = Optional.empty();
        o.ifPresent(x -> {});
        o.ifPresentOrElse(x -> {}, () -> {});
        return List.of(o.filter(x -> true), o.flatMap(x -> Optional.of(x)), o.map(x -> x), o.isEmpty(), o.isPresent(),
            e.or(() -> Optional.of(new Item(2))), e.orElseGet(() -> new Item(3)), o.orElseThrow(),
            o.orElseThrow(IllegalStateException::new), o.stream().count());
    }

    public static Object sortedComparators() {
        Comparator<Item> c = (a, b) -> 0;
        return List.of(new TreeSet<Item>(c).comparator(), new PriorityQueue<Item>(c).comparator(),
            java.util.Collections.min(items(), c));
    }

    // a list of the program that extends AbstractList: the iterator of AbstractList calls its get method
    static final class ItemList extends AbstractList<Item> {
        public Item get(int i) { return new Item(3); }
        public int size() { return 1; }
    }

    public static Object programListIterator() {
        return new ItemList().iterator().next();
    }

    public static Object programSubList() {
        return new ItemList().subList(0, 1).get(0);
    }

    // collections, maps and iterators of the program that the models read: the models call their methods
    // (AbstractJDKModels.programContents)
    static final class ItemIterator implements Iterator<Item> {
        private boolean done = false;
        public boolean hasNext() { return !done; }
        public Item next() {
            if (done) throw new NoSuchElementException();
            done = true;
            return new Item(5);
        }
    }

    static final class ItemSet extends AbstractSet<Item> {
        public Iterator<Item> iterator() { return new ItemIterator(); }
        public int size() { return 1; }
    }

    static final class ItemEntry implements Map.Entry<String, Item> {
        public String getKey() { return "a"; }
        public Item getValue() { return new Item(6); }
        public Item setValue(Item v) { return v; }
    }

    static final class ItemEntryIterator implements Iterator<Map.Entry<String, Item>> {
        private boolean done = false;
        public boolean hasNext() { return !done; }
        public Map.Entry<String, Item> next() {
            if (done) throw new NoSuchElementException();
            done = true;
            return new ItemEntry();
        }
    }

    static final class ItemEntrySet extends AbstractSet<Map.Entry<String, Item>> {
        public Iterator<Map.Entry<String, Item>> iterator() { return new ItemEntryIterator(); }
        public int size() { return 1; }
    }

    static final class ItemMap extends AbstractMap<String, Item> {
        public Set<Map.Entry<String, Item>> entrySet() { return new ItemEntrySet(); }
    }

    // a set of the program whose iterator streams a set that the analysis cannot tell apart from the set itself: the
    // nested read returns the contents that the reads found so far (AbstractJDKModels.programContents)
    static final class SelfSet extends AbstractSet<Item> {
        Set<Item> inner;
        public Iterator<Item> iterator() { return inner.stream().iterator(); }
        public int size() { return inner.size(); }
    }

    public static Object programSelfSetCopy() {
        Set<Item> items = new HashSet<>();
        items.add(new Item(7));
        SelfSet s = new SelfSet();
        s.inner = System.nanoTime() < 0 ? s : items;
        return new ArrayList<Item>(s).get(0);
    }

    public static Object programSetCopy() {
        return new ArrayList<Item>(new ItemSet()).get(0);
    }

    public static Object programMapPutAll() {
        Map<String, Item> map = new HashMap<>();
        map.putAll(new ItemMap());
        return map.values().iterator().next();
    }

    public static Object programSetStream() {
        return new ItemSet().stream().findFirst().get();
    }

    public static Object programIteratorSpliterator() {
        Spliterator<Item> s = Spliterators.spliteratorUnknownSize(new ItemIterator(), 0);
        return java.util.stream.StreamSupport.stream(s, false).findFirst().get();
    }

    public static Object baseStreamAndSpliterators() {
        Object a = java.util.stream.Stream.of(new Item(1)).unordered().iterator().next();
        Spliterator<Item> s = Spliterators.spliterator(items().iterator(), 1L, 0);
        Spliterator<Item> t = s.trySplit();
        s.tryAdvance(i -> {});
        s.forEachRemaining(i -> {});
        return List.of(a, t == null ? "none" : t);
    }

    public static Object streamIteratorNext() {
        return items().stream().iterator().next();
    }

    // the combinators of the JDK call the functions that they get (AbstractInterpreter.combinatorClasses)
    public static Object predicateNegateCalls() {
        List<Item> seen = new ArrayList<>();
        java.util.function.Predicate<Item> p = i -> seen.add(new Item(9));
        items().stream().filter(p.negate()).count();
        return seen.get(0);
    }

    public static Object comparatorComparingCalls() {
        List<Item> seen = new ArrayList<>();
        Comparator<Item> c = Comparator.comparing((Item i) -> { seen.add(new Item(9)); return i; });
        c.reversed().compare(new Item(1), new Item(2));
        return seen.get(0);
    }

    public static Object functionAndThenCalls() {
        List<Item> seen = new ArrayList<>();
        java.util.function.Function<Item, Item> f = i -> { seen.add(new Item(9)); return i; };
        f.andThen(f).apply(new Item(1));
        return seen.get(0);
    }

    // Objects.equals only calls equals of its argument: it does not change the contents of a collection
    public static Object objectsEqualsKeepsContents() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        java.util.Objects.equals(list, new ArrayList<Item>());
        return list.get(0);
    }

    // an iterator of a list is not a String (AbstractInterpreter.viewMayBe): the cast removes it
    public static Object viewCastToString() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        Object o = either(System.nanoTime() > 0, "a", list.iterator());
        ((String) o).compareTo("b");
        return list.get(0);
    }

    // hashCode of an iterator (the identity hash code of Object) does not change the contents of the list
    public static Object viewHashCode() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.iterator().hashCode();
        return list.get(0);
    }

    // -------------------------------------------------------------------------------------------------------------
    // XML parsers call the handlers of the program: SAX parsers the ContentHandler, ErrorHandler, EntityResolver,
    // DTDHandler and LexicalHandler, DOM parsers (DocumentBuilder) the ErrorHandler and EntityResolver

    static final class Elements extends org.xml.sax.helpers.DefaultHandler {
        int elements = 0;
        Item last;
        final StringBuilder text = new StringBuilder();

        @Override public void startElement(String uri, String localName, String qName, org.xml.sax.Attributes atts) {
            elements++;
            last = new Item(atts.getLength());
        }

        @Override public void characters(char[] ch, int start, int length) { text.append(ch, start, length); }
    }

    static final class Errors implements org.xml.sax.ErrorHandler {
        int errors = 0;
        Item last;

        @Override public void warning(org.xml.sax.SAXParseException e) { last = new Item(1); }

        @Override public void error(org.xml.sax.SAXParseException e) { errors++; last = new Item(2); }

        @Override public void fatalError(org.xml.sax.SAXParseException e) throws org.xml.sax.SAXException {
            errors++;
            last = new Item(3);
            throw e;
        }
    }

    static final class Comments extends org.xml.sax.helpers.DefaultHandler implements org.xml.sax.ext.LexicalHandler {
        Item last;

        @Override public void comment(char[] ch, int start, int length) { last = new Item(length); }
        @Override public void startDTD(String name, String publicId, String systemId) { }
        @Override public void endDTD() { }
        @Override public void startEntity(String name) { }
        @Override public void endEntity(String name) { }
        @Override public void startCDATA() { }
        @Override public void endCDATA() { }
    }

    private static org.xml.sax.InputSource xml(String s) { return new org.xml.sax.InputSource(new java.io.StringReader(s)); }

    public static int saxParserCallsHandler() throws Exception {
        Elements h = new Elements();
        javax.xml.parsers.SAXParserFactory.newInstance().newSAXParser().parse(xml("<a x='1' y='2'><b>hi</b></a>"), h);
        return h.elements * 100 + h.last.value() * 10 + h.text.length();
    }

    public static int xmlReaderCallsContentHandler() throws Exception {
        Elements h = new Elements();
        org.xml.sax.XMLReader reader = javax.xml.parsers.SAXParserFactory.newInstance().newSAXParser().getXMLReader();
        reader.setContentHandler(h);
        reader.parse(xml("<a><b x='1'>hi</b></a>"));
        return h.elements * 100 + h.last.value() * 10 + h.text.length();
    }

    public static int xmlReaderCallsLexicalHandler() throws Exception {
        Comments h = new Comments();
        org.xml.sax.XMLReader reader = javax.xml.parsers.SAXParserFactory.newInstance().newSAXParser().getXMLReader();
        reader.setContentHandler(h);
        reader.setProperty("http://xml.org/sax/properties/lexical-handler", h);
        reader.parse(xml("<a><!--four--></a>"));
        return h.last.value();
    }

    public static int documentBuilderCallsErrorHandler() {
        Errors h = new Errors();
        try {
            javax.xml.parsers.DocumentBuilder builder = javax.xml.parsers.DocumentBuilderFactory.newInstance().newDocumentBuilder();
            builder.setErrorHandler(h);
            builder.parse(xml("<a><b></a>"));
        } catch (Exception e) {
            return h.errors * 10 + h.last.value();
        }
        return 0;
    }

    // ServiceLoader: the provider of Plugin is declared in META-INF/services of the test resources
    public interface Plugin { int id(); }

    public static final class PluginA implements Plugin {
        static int created = 0;
        public PluginA() { created++; }
        @Override public int id() { return 7; }
    }

    public static int serviceLoaderFindsProviders() {
        int sum = 0;
        for (Plugin p : java.util.ServiceLoader.load(Plugin.class)) sum += p.id() * 10;
        return sum + PluginA.created;
    }

    public static int serviceLoaderForEach() {
        int[] sum = {0};
        java.util.ServiceLoader.load(Plugin.class).forEach(p -> sum[0] += p.id());
        return sum[0];
    }

    // DriverManager calls the drivers that the program registers
    static final class TestDriver implements java.sql.Driver {
        Item last;
        @Override public java.sql.Connection connect(String url, java.util.Properties info) {
            last = new Item(url.length());
            return null;
        }
        @Override public boolean acceptsURL(String url) { return url.startsWith("jdbc:test:"); }
        @Override public java.sql.DriverPropertyInfo[] getPropertyInfo(String url, java.util.Properties info) { return new java.sql.DriverPropertyInfo[0]; }
        @Override public int getMajorVersion() { return 1; }
        @Override public int getMinorVersion() { return 0; }
        @Override public boolean jdbcCompliant() { return false; }
        @Override public java.util.logging.Logger getParentLogger() { return null; }
    }

    public static int driverManagerCallsDriver() throws Exception {
        TestDriver d = new TestDriver();
        java.sql.DriverManager.registerDriver(d);
        int noDriver = 0;
        try {
            java.sql.DriverManager.getConnection("jdbc:test:db");
        } catch (java.sql.SQLException e) {
            // the driver does not connect
            noDriver = 1;
        }
        java.sql.Driver found = java.sql.DriverManager.getDriver("jdbc:test:x");
        java.sql.DriverManager.deregisterDriver(d);
        return d.last.value() * 100 + (found == d ? 10 : 0) + noDriver;
    }

    // template methods of library classes that the program extends call the methods of the program
    static final class Bag extends java.util.AbstractCollection<Integer> {
        Item last;
        @Override public java.util.Iterator<Integer> iterator() { return java.util.List.of(1, 2).iterator(); }
        @Override public int size() { return 2; }
        @Override public boolean contains(Object o) { last = new Item((Integer) o); return true; }
    }

    public static int abstractCollectionCallsContains() {
        Bag b = new Bag();
        boolean all = b.containsAll(java.util.List.of(5));
        return b.last.value() * 10 + (all ? 1 : 0);
    }

    static final class CountingStream extends java.io.InputStream {
        int reads = 0;
        @Override public int read() { reads++; return reads <= 3 ? 'a' : -1; }
    }

    public static int inputStreamReadCallsRead() throws Exception {
        CountingStream in = new CountingStream();
        int n = in.read(new byte[8], 0, 8);
        return n * 10 + in.reads;
    }

    static final class Lookup extends java.util.AbstractMap<String, Integer> {
        Item last;
        @Override public java.util.Set<java.util.Map.Entry<String, Integer>> entrySet() { return java.util.Set.of(); }
        @Override public Integer get(Object key) { last = new Item(((String) key).length()); return null; }
    }

    public static int mapDefaultMethodCallsGet() {
        Lookup m = new Lookup();
        int v = m.getOrDefault("abc", 4);
        return m.last.value() * 10 + v;
    }

    // pattern-matching switches (invokedynamic SwitchBootstraps.typeSwitch/enumSwitch); the guards restart the switch
    private static int classify(Object x) {
        return switch (x) {
            case null -> 9;
            case String s when s.length() > 5 -> 1;
            case String s -> 2;
            case Integer i -> 3;
            case Item it -> it.value();
            default -> 0;
        };
    }

    public static int typeSwitchOnClasses() {
        Object[] xs = {"abc", 5, new Item(4), null, 2.0, "abcdefg"};
        int sum = 0;
        for (Object x : xs) sum = sum * 10 + classify(x);
        return sum;
    }

    private static int constant(String s) {
        return switch (s) {
            case "a" -> 1;
            case String t when t.isEmpty() -> 2;
            case "b" -> 3;
            default -> 4;
        };
    }

    public static int typeSwitchOnStrings() {
        return constant("a") * 1000 + constant("") * 100 + constant("b") * 10 + constant("c");
    }

    enum Color { RED, GREEN, BLUE }

    private static int color(Color c) {
        return switch (c) {
            case RED -> 1;
            case Color d when d.ordinal() > 1 -> 2;
            case GREEN -> 3;
            default -> 4;
        };
    }

    public static int enumSwitchWithGuards() {
        int nullCase;
        try {
            color(null);
            nullCase = 0;
        } catch (NullPointerException e) {
            nullCase = 5;
        }
        return color(Color.RED) * 1000 + color(Color.GREEN) * 100 + color(Color.BLUE) * 10 + nullCase;
    }

    // the pattern of JUnit's assertThrows: returns the exception if the executable throws one of the expected type
    @SuppressWarnings("unchecked")
    private static <T extends Throwable> T expectThrows(Class<T> expected, Runnable r) {
        try {
            r.run();
        } catch (Throwable e) {
            if (expected.isInstance(e)) return (T) e;
            throw new AssertionError("unexpected", e);
        }
        throw new AssertionError("nothing thrown");
    }

    public static int expectThrowsFromLibrary() {
        java.util.Queue<Integer> q = new java.util.ArrayDeque<>();
        java.util.NoSuchElementException e = expectThrows(java.util.NoSuchElementException.class, () -> q.element());
        java.util.Iterator<Integer> it = new java.util.ArrayList<Integer>().iterator();
        expectThrows(java.util.NoSuchElementException.class, it::next);
        expectThrows(IllegalStateException.class, it::remove);
        return e != null ? 1 : 0;
    }

    // JAXP factories: DatatypeFactory.newInstance finds the provider in META-INF/services of the test resources
    public static class TestDatatypeFactory extends javax.xml.datatype.DatatypeFactory {
        static Item last;
        public TestDatatypeFactory() { }
        @Override public javax.xml.datatype.Duration newDuration(String s) { last = new Item(s.length()); return null; }
        @Override public javax.xml.datatype.Duration newDuration(long ms) { return null; }
        @Override public javax.xml.datatype.Duration newDuration(boolean positive, java.math.BigInteger years, java.math.BigInteger months,
                java.math.BigInteger days, java.math.BigInteger hours, java.math.BigInteger minutes, java.math.BigDecimal seconds) { return null; }
        @Override public javax.xml.datatype.XMLGregorianCalendar newXMLGregorianCalendar() { return null; }
        @Override public javax.xml.datatype.XMLGregorianCalendar newXMLGregorianCalendar(String s) { return null; }
        @Override public javax.xml.datatype.XMLGregorianCalendar newXMLGregorianCalendar(java.util.GregorianCalendar cal) { return null; }
        @Override public javax.xml.datatype.XMLGregorianCalendar newXMLGregorianCalendar(java.math.BigInteger year, int month, int day,
                int hour, int minute, int second, java.math.BigDecimal fractionalSecond, int timezone) { return null; }
    }

    public static int jaxpFactoryFindsProvider() throws Exception {
        javax.xml.datatype.DatatypeFactory f = javax.xml.datatype.DatatypeFactory.newInstance();
        f.newDuration("P1D");
        return TestDatatypeFactory.last.value() * 10 + (f instanceof TestDatatypeFactory ? 1 : 0);
    }

    // a DocumentBuilder of the program: DocumentBuilder.parse(InputStream) calls its parse(InputSource)
    public static final class TestDocumentBuilder extends javax.xml.parsers.DocumentBuilder {
        static Item last;
        public TestDocumentBuilder() { }
        @Override public org.w3c.dom.Document parse(org.xml.sax.InputSource is) { last = new Item(is.getByteStream() != null ? 5 : 6); return null; }
        @Override public boolean isNamespaceAware() { return false; }
        @Override public boolean isValidating() { return false; }
        @Override public void setEntityResolver(org.xml.sax.EntityResolver er) { }
        @Override public void setErrorHandler(org.xml.sax.ErrorHandler eh) { }
        @Override public org.w3c.dom.Document newDocument() { return null; }
        @Override public org.w3c.dom.DOMImplementation getDOMImplementation() { return null; }
    }

    public static int programDocumentBuilderParse() throws Exception {
        javax.xml.parsers.DocumentBuilder b = new TestDocumentBuilder();
        b.parse(new java.io.ByteArrayInputStream(new byte[] { 60, 97, 47, 62 }));
        return TestDocumentBuilder.last.value();
    }

    // Class.forName with a name that is one of several string literals
    public static class ForNameBase { public ForNameBase() { } public int value() { return 0; } }
    public static final class ForNameA extends ForNameBase { public ForNameA() { } @Override public int value() { return 1; } }
    public static final class ForNameB extends ForNameBase { public ForNameB() { } @Override public int value() { return 2; } }

    public static int forNameOfSeveralLiterals() throws Exception {
        String[] names = { "sturdy.language.bytecode.programs.JDKModelTargets$ForNameA",
                           "sturdy.language.bytecode.programs.JDKModelTargets$ForNameB" };
        int sum = 0;
        for (String n : names)
            sum = sum * 10 + ((ForNameBase) Class.forName(n).getDeclaredConstructor().newInstance()).value();
        return sum;
    }

    // the resources of the program (ProjectResources): Class.getResourceAsStream (relative to the package of the class
    // or absolute), ClassLoader.getSystemResourceAsStream, Properties.load of a resource, propertyNames and
    // stringPropertyNames, and Class.forName of the class names of the properties
    public static int resourceProperties() throws Exception {
        java.util.Properties props = new java.util.Properties();
        try (java.io.InputStream in = JDKModelTargets.class.getResourceAsStream("model-targets.properties")) {
            props.load(in);
        }
        int sum = 0;
        for (java.util.Enumeration<?> e = props.propertyNames(); e.hasMoreElements(); ) {
            String key = (String) e.nextElement();
            if (key.startsWith("plugin."))
                sum += ((ForNameBase) Class.forName(props.getProperty(key)).getDeclaredConstructor().newInstance()).value();
        }
        java.io.InputStream abs = JDKModelTargets.class.getResourceAsStream("/sturdy/language/bytecode/programs/model-targets.properties");
        // the result is not compared with the JVM: the tests run in a class loader of sbt, not in the system class loader
        java.io.InputStream sys = ClassLoader.getSystemResourceAsStream("sturdy/language/bytecode/programs/model-targets.properties");
        if (sys != null) sys.close();
        java.io.InputStream missing = JDKModelTargets.class.getResourceAsStream("missing.properties");
        int npe = 0;
        try { JDKModelTargets.class.getResourceAsStream(null); } catch (NullPointerException e) { npe = 1; }
        return sum * 10000 + props.stringPropertyNames().size() * 1000 + (abs != null ? 100 : 0)
            + (missing == null ? 100000 : 0) + npe * 1000000;
    }

    // the URLs of the resources of the program (Class.getResource, ClassLoader.getSystemResource), URL.openStream of
    // them, and properties with defaults (Properties(Properties)), whose getProperty looks up the defaults (as
    // freemind loads its default preferences from freemind.properties)
    public static int resourceURLs() throws Exception {
        java.net.URL url = JDKModelTargets.class.getResource("model-targets.properties");
        java.util.Properties defaults = new java.util.Properties();
        try (java.io.InputStream in = url.openStream()) {
            defaults.load(in);
        }
        java.util.Properties props = new java.util.Properties(defaults);
        props.setProperty("plugin.a", "sturdy.language.bytecode.programs.JDKModelTargets$ForNameB");
        int sum = ((ForNameBase) Class.forName(props.getProperty("plugin.a")).getDeclaredConstructor().newInstance()).value() * 10
            + ((ForNameBase) Class.forName(props.getProperty("plugin.b")).getDeclaredConstructor().newInstance()).value();
        // the result is not compared with the JVM: the tests run in a class loader of sbt, not in the system class loader
        java.net.URL sys = ClassLoader.getSystemResource("sturdy/language/bytecode/programs/model-targets.properties");
        if (sys != null) sys.openStream().close();
        java.net.URL missing = JDKModelTargets.class.getResource("missing.properties");
        // the class loader of the class (null in the concrete interpreter), whose getResource finds the resources of
        // the program
        ClassLoader loader = JDKModelTargets.class.getClassLoader();
        if (loader != null) {
            java.net.URL viaLoader = loader.getResource("sturdy/language/bytecode/programs/model-targets.properties");
            if (viaLoader != null) viaLoader.openStream().close();
        }
        return sum + (missing == null ? 100 : 0) + props.getProperty("title").length() * 1000;
    }

    // the defaults of properties loaded from a resource, and the properties themselves from a stream that is no
    // resource (unknown to the analysis): the tokens of a property of the defaults are class names, whose classes are
    // instantiated (as freemind creates its modes, see FreeMindStarter.readUsersPreferences and ModesCreator)
    public static int resourceDefaultsAndTokens() throws Exception {
        java.util.Properties defaults = new java.util.Properties();
        try (java.io.InputStream in = JDKModelTargets.class.getResourceAsStream("model-targets.properties")) {
            defaults.load(in);
        }
        java.util.Properties props = new java.util.Properties(defaults);
        props.load(new java.io.ByteArrayInputStream("user=1\n".getBytes()));
        java.util.StringTokenizer tokens = new java.util.StringTokenizer(props.getProperty("plugins"), ",");
        int sum = 0;
        while (tokens.hasMoreTokens()) {
            String cls = tokens.nextToken();
            String alias = tokens.nextToken();
            sum = sum * 10 + ((ForNameBase) Class.forName(cls).getDeclaredConstructor().newInstance()).value() + alias.length() * 100;
        }
        return sum + props.getProperty("user").length() * 1000;
    }

    // AccessController.doPrivileged runs the action and returns its result; doPrivileged of a PrivilegedExceptionAction
    // wraps the checked exceptions of the action in a PrivilegedActionException, and unchecked exceptions propagate (as
    // xerces reads system properties and creates its parsers)
    static final class Privileged implements java.security.PrivilegedAction<ForNameBase> {
        public ForNameBase run() { return new ForNameA(); }
    }
    static final class PrivilegedChecked implements java.security.PrivilegedExceptionAction<ForNameBase> {
        final int mode;
        PrivilegedChecked(int mode) { this.mode = mode; }
        public ForNameBase run() throws Exception {
            if (mode == 1) throw new java.io.IOException("checked");
            if (mode == 2) throw new IllegalStateException("unchecked");
            return new ForNameB();
        }
    }
    @SuppressWarnings("removal")
    public static int privilegedActions() throws Exception {
        int sum = java.security.AccessController.doPrivileged(new Privileged()).value();
        sum += java.security.AccessController.doPrivileged(new Privileged(), null).value();
        sum += java.security.AccessController.doPrivileged(new Privileged(), null, new java.security.Permission[0]).value();
        sum += java.security.AccessController.doPrivilegedWithCombiner(new Privileged()).value();
        sum += java.security.AccessController.doPrivilegedWithCombiner(new Privileged(), null, new java.security.Permission[0]).value();
        sum += java.security.AccessController.doPrivileged(new PrivilegedChecked(0)).value();
        sum += java.security.AccessController.doPrivileged(new PrivilegedChecked(0), null).value();
        sum += java.security.AccessController.doPrivileged(new PrivilegedChecked(0), null, new java.security.Permission[0]).value();
        sum += java.security.AccessController.doPrivilegedWithCombiner(new PrivilegedChecked(0)).value();
        sum += java.security.AccessController.doPrivilegedWithCombiner(new PrivilegedChecked(0), null, new java.security.Permission[0]).value();
        int wrapped = 0;
        try { java.security.AccessController.doPrivileged(new PrivilegedChecked(1)); }
        catch (java.security.PrivilegedActionException e) { wrapped = 1; }
        int unchecked = 0;
        try { java.security.AccessController.doPrivileged(new PrivilegedChecked(2)); }
        catch (IllegalStateException e) { unchecked = 1; }
        int npe = 0;
        try { java.security.AccessController.doPrivileged((java.security.PrivilegedAction<Object>) null); }
        catch (NullPointerException e) { npe = 1; }
        return sum + wrapped * 100 + unchecked * 200 + npe * 400;
    }

    // ClassLoader.loadClass finds the class by its name without initializing it, or calls findClass of a class loader
    // of the program for the names that its parents do not find (as plugin loaders do)
    static int loadedClassInitialized = 0;
    static final class LoadedClass { static { loadedClassInitialized = 1; } }
    static final class PluginLoader extends ClassLoader {
        PluginLoader(ClassLoader parent) { super(parent); }
        @Override protected Class<?> findClass(String name) throws ClassNotFoundException {
            if (name.equals("plugin.B")) return ForNameB.class;
            throw new ClassNotFoundException(name);
        }
    }
    public static int loadClasses() throws Exception {
        ClassLoader loader = new PluginLoader(JDKModelTargets.class.getClassLoader());
        Class<?> loaded = loader.loadClass("sturdy.language.bytecode.programs.JDKModelTargets$LoadedClass");
        int notInitialized = loadedClassInitialized == 0 ? 0 : 1;
        int a = ((ForNameBase) loader.loadClass("sturdy.language.bytecode.programs.JDKModelTargets$ForNameA").getDeclaredConstructor().newInstance()).value();
        int b = ((ForNameBase) loader.loadClass("plugin.B").getDeclaredConstructor().newInstance()).value();
        int missing = 0;
        try { loader.loadClass("plugin.C"); } catch (ClassNotFoundException e) { missing = 1; }
        return a * 10 + b + missing * 100 + (loaded == LoadedClass.class ? 1000 : 0) + notInitialized * 10000;
    }

    // the results of library methods without a model: the analysis infers the class of the returned object from the
    // bytecode of the method (analyses.LibraryAllocations), e.g., the Rectangle2D.Double of createIntersection, the
    // Path2D.Double of AffineTransform.createTransformedShape, and the argument that AffineTransform.transform returns
    // (the classes of java.awt.geom, unlike java.awt.Rectangle, need no natives)
    public static int allocatedResults() {
        java.awt.geom.Rectangle2D r = new java.awt.geom.Rectangle2D.Double(0, 0, 10, 10)
            .createIntersection(new java.awt.geom.Rectangle2D.Double(5, 5, 10, 10));
        java.awt.geom.AffineTransform at = java.awt.geom.AffineTransform.getTranslateInstance(1, 2);
        java.awt.Shape shape = at.createTransformedShape(r);
        java.awt.geom.Point2D target = new java.awt.geom.Point2D.Double();
        java.awt.geom.Point2D p = at.transform(new java.awt.geom.Point2D.Double(3, 4), target);
        java.awt.geom.Point2D q = at.transform(new java.awt.geom.Point2D.Double(3, 4), null);
        java.awt.geom.Rectangle2D bounds = shape.getBounds2D();
        return (int) r.getWidth() + (int) bounds.getX() * 10 + (p == target ? 100 : 0) + (int) q.getY() * 1000 +
            (shape instanceof java.awt.geom.Path2D.Double ? 10000 : 0) + (r instanceof java.awt.geom.Rectangle2D.Double ? 100000 : 0);
    }

    // the fields of JDK objects that the analysis tracks for unmodeled methods: what constructors and setters store
    // from their arguments, and getters return (EventObject.getSource, PropertyChangeEvent.getNewValue)
    public static int libraryFieldAccessors() {
        java.util.EventObject e = new java.util.EventObject(new ForNameA());
        int a = ((ForNameBase) e.getSource()).value();
        java.beans.PropertyChangeEvent pe = new java.beans.PropertyChangeEvent(new ForNameB(), "p", null, new ForNameA());
        int b = ((ForNameBase) pe.getNewValue()).value() + ((ForNameBase) pe.getSource()).value() * 10;
        return a * 100 + b;
    }

    // listeners that JDK code calls: a library method that registers a listener (addPropertyChangeListener,
    // EventListenerList.add) calls its methods (as Swing and AWT call the listeners of components)
    static final class ChangeCounter implements java.beans.PropertyChangeListener {
        int calls = 0;
        public void propertyChange(java.beans.PropertyChangeEvent e) { calls += e.getPropertyName().length(); }
    }
    static final class ListedListener implements java.beans.PropertyChangeListener {
        int calls = 0;
        public void propertyChange(java.beans.PropertyChangeEvent e) { calls++; }
    }
    public static int listenerCallbacks() {
        java.beans.PropertyChangeSupport support = new java.beans.PropertyChangeSupport(new Object());
        ChangeCounter counter = new ChangeCounter();
        support.addPropertyChangeListener(counter);
        int[] lambdaCalls = new int[1];
        support.addPropertyChangeListener("q", e -> lambdaCalls[0]++);
        support.firePropertyChange("p", 1, 2);
        support.firePropertyChange("q", 1, 2);
        javax.swing.event.EventListenerList list = new javax.swing.event.EventListenerList();
        ListedListener listed = new ListedListener();
        list.add(java.beans.PropertyChangeListener.class, listed);
        for (java.beans.PropertyChangeListener l : list.getListeners(java.beans.PropertyChangeListener.class))
            l.propertyChange(new java.beans.PropertyChangeEvent(list, "r", null, null));
        return counter.calls + lambdaCalls[0] * 10 + listed.calls * 100;
    }

    // the context class loader of the thread (null in the concrete interpreter), and the static final fields of JDK
    // classes, which the analysis infers from their static initializers (Collections.EMPTY_LIST)
    public static int contextLoaderAndStaticFields() throws Exception {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        if (loader != null) {
            java.net.URL url = loader.getResource("sturdy/language/bytecode/programs/model-targets.properties");
            if (url != null) url.openStream().close();
        }
        java.util.List<?> empty = java.util.Collections.EMPTY_LIST;
        java.util.Map<?, ?> emptyMap = java.util.Collections.EMPTY_MAP;
        return empty.size() + emptyMap.size() * 10 + (empty.iterator().hasNext() ? 100 : 0);
    }

    // Properties.getProperty with a known key returns the values of the key (KeyedPropertiesTest)
    static String keyedProperty() {
        java.util.Properties p = new java.util.Properties();
        p.setProperty("a", "valueA");
        p.setProperty("b", "valueB");
        return p.getProperty("a");
    }
    // the factories of registries (ModelPrecisionTest)
    static Object registryLogger() { return java.util.logging.Logger.getLogger("x"); }
    static Object registryCalendar() { return java.util.Calendar.getInstance(); }
    static Object registryMessageDigest() throws Exception { return java.security.MessageDigest.getInstance("MD5"); }
    static Object registryKeyStroke() { return javax.swing.KeyStroke.getKeyStroke("control S"); }
    static Object registryCursor() { return java.awt.Cursor.getPredefinedCursor(java.awt.Cursor.HAND_CURSOR); }
    static Object registryBundle() { return java.util.ResourceBundle.getBundle("x"); }
    // the tokens of a string that is one of known strings or of a string whose content is not tracked
    static String partiallyKnownTokens() {
        String s = System.nanoTime() > 0 ? "tokenA,tokenB" : new String(new char[] {'c'});
        return new java.util.StringTokenizer(s, ",").nextToken();
    }
    // properties that are also filled otherwise return the values of all keys
    static String untrackedProperty() throws Exception {
        java.util.Properties p = new java.util.Properties();
        p.setProperty("a", "valueA");
        p.setProperty("b", "valueB");
        p.load(new java.io.ByteArrayInputStream("c=1\n".getBytes()));
        return p.getProperty("a");
    }

    // StringTokenizer: the tokens of known strings (with the delimiters of the constructor, the default delimiters, or
    // the delimiters returned as tokens), as freemind reads the classes of its modes from a property
    public static int stringTokenizers() throws Exception {
        java.util.StringTokenizer t = new java.util.StringTokenizer(
            "sturdy.language.bytecode.programs.JDKModelTargets$ForNameA,A;sturdy.language.bytecode.programs.JDKModelTargets$ForNameB,B", ",;");
        int sum = 0;
        while (t.hasMoreTokens()) {
            String cls = t.nextToken();
            String alias = (String) t.nextElement();
            sum = sum * 10 + ((ForNameBase) Class.forName(cls).getDeclaredConstructor().newInstance()).value() + alias.length() * 100;
        }
        java.util.StringTokenizer w = new java.util.StringTokenizer("a bb\tccc");
        int lengths = 0;
        while (w.hasMoreTokens()) lengths += w.nextToken().length();
        java.util.StringTokenizer d = new java.util.StringTokenizer("x,y", ",", true);
        int count = 0;
        while (d.hasMoreTokens()) { d.nextToken(); count++; }
        int nse = 0;
        try { d.nextToken(); } catch (java.util.NoSuchElementException e) { nse = 1; }
        int npe = 0;
        try { new java.util.StringTokenizer(null); } catch (NullPointerException e) { npe = 1; }
        return sum + lengths * 1000 + count * 10000 + nse * 100000 + npe * 1000000;
    }

    // the system property of the factory takes precedence over the providers in META-INF/services
    public static final class PropertyDatatypeFactory extends TestDatatypeFactory {
        static Item last;
        public PropertyDatatypeFactory() { }
        @Override public javax.xml.datatype.Duration newDuration(String s) { last = new Item(s.length() + 100); return null; }
    }

    public static int jaxpFactoryFromSystemProperty() throws Exception {
        String key = "javax.xml.datatype.DatatypeFactory";
        System.setProperty(key, "sturdy.language.bytecode.programs.JDKModelTargets$PropertyDatatypeFactory");
        try {
            javax.xml.datatype.DatatypeFactory f = javax.xml.datatype.DatatypeFactory.newInstance();
            f.newDuration("P2D");
            return PropertyDatatypeFactory.last.value() * 10 + (f instanceof PropertyDatatypeFactory ? 1 : 0);
        } finally {
            System.clearProperty(key);
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // natives of the VM: threads, the runtime, the system, files

    static final class Counter implements Runnable {
        int runs = 0;
        @Override public void run() { runs++; }
    }

    static final class Failing extends Thread {
        @Override public void run() { throw new IllegalStateException(); }
    }

    static final class Recorder implements Thread.UncaughtExceptionHandler {
        int calls = 0;
        @Override public void uncaughtException(Thread t, Throwable e) { calls += e instanceof IllegalStateException ? 1 : 10; }
    }

    // Thread.getNextThreadIdOffset
    public static int threadIdsIncrease() {
        Thread a = new Thread(new Counter());
        Thread b = new Thread(new Counter());
        return (b.threadId() > a.threadId() ? 1 : 0) + (a.threadId() > Thread.currentThread().threadId() ? 10 : 0);
    }

    // Thread.start0
    public static int threadStartJoin() throws InterruptedException {
        Counter c = new Counter();
        Thread t = new Thread(c);
        t.start();
        t.join();
        return c.runs * 100 + (t.isAlive() ? 10 : 0) + (t.getState() == Thread.State.TERMINATED ? 1 : 0);
    }

    // Thread.start0, an uncaught exception goes to the handler of the thread
    public static int threadUncaughtException() throws InterruptedException {
        Recorder r = new Recorder();
        Thread t = new Failing();
        t.setUncaughtExceptionHandler(r);
        t.start();
        t.join();
        return r.calls;
    }

    // Thread.holdsLock
    public static int threadHoldsLock() {
        Object o = new Object();
        int r = Thread.holdsLock(o) ? 1 : 0;
        synchronized (o) { r = r * 10 + (Thread.holdsLock(o) ? 1 : 0); }
        return r * 10 + (Thread.holdsLock(o) ? 1 : 0);
    }

    static synchronized int lockedByStaticMethod() { return Thread.holdsLock(JDKModelTargets.class) ? 1 : 0; }

    // Thread.holdsLock in a synchronized method
    public static int threadHoldsLockOfSynchronizedMethod() {
        return lockedByStaticMethod() * 10 + (Thread.holdsLock(JDKModelTargets.class) ? 1 : 0);
    }

    // Thread.holdsLock(null)
    public static int threadHoldsLockNull() {
        try { return Thread.holdsLock(null) ? 1 : 2; } catch (NullPointerException e) { return 3; }
    }

    // Thread.interrupt0 and Thread.sleep0
    public static int threadInterruptSleep() {
        Thread.currentThread().interrupt();
        try {
            Thread.sleep(1);
            return 0;
        } catch (InterruptedException e) {
            return Thread.currentThread().isInterrupted() ? 2 : 1;
        }
    }

    // Thread.sleep0 and Thread.yield0
    public static int threadSleepYield() throws InterruptedException {
        Thread.sleep(0, 1);
        Thread.yield();
        return 1;
    }

    // Thread.setPriority0
    public static int threadSetPriority() {
        Thread t = Thread.currentThread();
        int old = t.getPriority();
        t.setPriority(3);
        int p = t.getPriority();
        t.setPriority(old);
        return p;
    }

    // Thread.getThreads and Thread.dumpThreads
    public static int threadAllStackTraces() {
        return Thread.getAllStackTraces().containsKey(Thread.currentThread()) ? 1 : 0;
    }

    // Runtime.gc, freeMemory, totalMemory and maxMemory
    public static int runtimeMemory() {
        Runtime r = Runtime.getRuntime();
        r.gc();
        System.gc();
        long free = r.freeMemory(), total = r.totalMemory(), max = r.maxMemory();
        return (0 <= free && free <= total ? 1 : 0) + (total <= max ? 10 : 0);
    }

    // NullPointerException.getExtendedNPEMessage (the message differs between the VM and the interpreter)
    public static int extendedNPEMessage() {
        try {
            Object o = null;
            return o.hashCode();
        } catch (NullPointerException e) {
            e.getMessage();
            return 2;
        }
    }

    // System.mapLibraryName
    public static int mapLibraryName() {
        String n = System.mapLibraryName("sturdy");
        return n.contains("sturdy") ? 1 : 0;
    }

    // ProcessEnvironment.environ
    public static int environmentVariable() {
        return System.getenv("STURDY_JDK_MODELS_UNDEFINED_VARIABLE") == null ? 1 : 0;
    }

    // AccessController.getStackAccessControlContext and getInheritedAccessControlContext
    @SuppressWarnings("removal")
    public static int accessControlContext() {
        return java.security.AccessController.getContext() != null ? 1 : 0;
    }

    // UnixFileSystem.getBooleanAttributes0, checkAccess0, getLength0, getLastModifiedTime0 and list0 of a file that does
    // not exist
    public static int fileThatDoesNotExist() {
        java.io.File f = new java.io.File("/sturdy-jdk-models-file-that-does-not-exist");
        return (f.exists() ? 1 : 0) + (f.isDirectory() ? 2 : 0) + (f.canRead() ? 4 : 0) + (int) f.length()
            + (int) f.lastModified() + (f.list() == null ? 8 : 0) + (f.delete() ? 16 : 0);
    }

    // UnixFileSystem.getBooleanAttributes0, checkAccess0 and canonicalize0 of the root directory
    public static int rootDirectory() throws java.io.IOException {
        java.io.File f = new java.io.File("/");
        return (f.exists() ? 1 : 0) + (f.isDirectory() ? 2 : 0) + (f.isFile() ? 4 : 0) + (f.canRead() ? 8 : 0)
            + (new java.io.File("/./").getCanonicalPath().equals("/") ? 16 : 0);
    }

    // UnixFileSystem.createFileExclusively0 in a directory that does not exist
    public static int createFileInDirectoryThatDoesNotExist() {
        try {
            return new java.io.File("/sturdy-jdk-models-file-that-does-not-exist/f").createNewFile() ? 1 : 2;
        } catch (java.io.IOException e) {
            return 3;
        }
    }

    // -------------------------------------------------------------------------------------------------------------
    // natives of the reflection API

    static final class Nested { }

    public record Point(int x, int y) { }

    public sealed interface Shape permits Square, Circle { }
    public static final class Square implements Shape { }
    public static final class Circle implements Shape { }

    public static class Generic<A, B extends Comparable<B>> { public A a; public B b; }

    public @interface Defaults {
        int i() default 5;
        long l() default 6L;
        float f() default 1.5f;
        double d() default 2.5;
        String s() default "abc";
        Class<?> c() default Item.class;
    }

    // Class.getNestHost0
    public static int nestHost() {
        return (Nested.class.getNestHost() == JDKModelTargets.class ? 1 : 0) + (Nested.class.isNestmateOf(Point.class) ? 10 : 0)
            + (String.class.getNestHost() == String.class ? 100 : 0);
    }

    // Class.isRecord0 and Class.getRecordComponents0
    public static int recordComponents() {
        java.lang.reflect.RecordComponent[] cs = Point.class.getRecordComponents();
        return (Point.class.isRecord() ? 1 : 0) + (Nested.class.isRecord() ? 2 : 0) + cs.length * 10
            + (cs[1].getName().equals("y") ? 100 : 0) + (cs[0].getType() == int.class ? 1000 : 0)
            + (Nested.class.getRecordComponents() == null ? 10000 : 0);
    }

    // Class.getPermittedSubclasses0
    public static int permittedSubclasses() {
        Class<?>[] cs = Shape.class.getPermittedSubclasses();
        return (Shape.class.isSealed() ? 1 : 0) + (Nested.class.isSealed() ? 2 : 0) + cs.length * 10
            + (Arrays.asList(cs).contains(Circle.class) ? 100 : 0);
    }

    // Class.getInterfaces0
    public static int interfaces() {
        Class<?>[] is = Item.class.getInterfaces();
        return is.length * 10 + (is[0] == Comparable.class ? 1 : 0) + int[].class.getInterfaces().length * 100;
    }

    // Class.getGenericSignature0
    public static int genericSignature() {
        java.lang.reflect.TypeVariable<?>[] ps = Generic.class.getTypeParameters();
        return ps.length * 10 + (ps[1].getName().equals("B") ? 1 : 0) + Nested.class.getTypeParameters().length * 100;
    }

    // Class.getDeclaredMethods0 and getDeclaredConstructors0
    public static int declaredMembers() {
        return Plain.class.getDeclaredMethods().length + Plain.class.getDeclaredConstructors().length * 10
            + Plain.class.getConstructors().length * 100 + Point.class.getConstructors().length * 1000;
    }

    // Executable.getParameters0 (the program is compiled without -parameters: the names are synthesized)
    public static int methodParameters() throws NoSuchMethodException {
        java.lang.reflect.Parameter[] ps = Item.class.getDeclaredMethod("compareTo", Item.class).getParameters();
        return ps.length * 10 + (ps[0].getName().equals("arg0") ? 1 : 0);
    }

    // Class.getRawAnnotations and Class.getConstantPool of a class without annotations
    public static int classWithoutAnnotations() {
        return Plain.class.getAnnotations().length + Plain.class.getDeclaredAnnotations().length;
    }

    // Class.getRawTypeAnnotations, Executable.getTypeAnnotationBytes0 and Field.getTypeAnnotationBytes0
    public static int typeAnnotations() throws ReflectiveOperationException {
        return Plain.class.getAnnotatedSuperclass().getAnnotations().length
            + Plain.class.getDeclaredMethod("copy").getAnnotatedReturnType().getAnnotations().length
            + Plain.class.getDeclaredField("value").getAnnotatedType().getAnnotations().length
            + (Plain.class.getDeclaredField("value").getAnnotatedType().getType() == int.class ? 10 : 0);
    }

    // the defaults of the elements of an annotation (Method.getDefaultValue): ConstantPool.getIntAt0, getLongAt0,
    // getFloatAt0, getDoubleAt0 and getUTF8At0
    public static int annotationDefaults() throws NoSuchMethodException {
        Class<Defaults> d = Defaults.class;
        int i = (Integer) d.getDeclaredMethod("i").getDefaultValue();
        long l = (Long) d.getDeclaredMethod("l").getDefaultValue();
        float f = (Float) d.getDeclaredMethod("f").getDefaultValue();
        double x = (Double) d.getDeclaredMethod("d").getDefaultValue();
        String s = (String) d.getDeclaredMethod("s").getDefaultValue();
        Class<?> c = (Class<?>) d.getDeclaredMethod("c").getDefaultValue();
        return i + (int) l * 10 + (int) (f * 2) * 100 + (int) (x * 2) * 1000 + s.length() * 10000 + (c == Item.class ? 100000 : 0);
    }

    // -------------------------------------------------------------------------------------------------------------
    // natives of Unsafe: memory off the heap and static fields

    static int staticCounter = 3;

    // Unsafe.allocateMemory0, setMemory0, copyMemory0 and the accesses of memory off the heap
    public static int directBuffer() {
        java.nio.ByteBuffer b = java.nio.ByteBuffer.allocateDirect(32);
        int zero = b.getLong(8) == 0 ? 1 : 0;
        b.putInt(0, 0x01020304);
        b.put(16, new byte[] { 1, 2, 3, 4, 5, 6, 7, 8, 9, 10 });
        byte[] back = new byte[10];
        b.get(16, back);
        java.nio.ByteBuffer le = b.duplicate().order(java.nio.ByteOrder.LITTLE_ENDIAN);
        return zero + b.get(0) * 10 + b.get(3) * 100 + back[9] * 1000 + (le.getInt(0) == 0x04030201 ? 100000 : 0)
            + (b.getShort(18) == 0x0304 ? 1000000 : 0);
    }

    // Unsafe.staticFieldBase0, staticFieldOffset0 and shouldBeInitialized0 (VarHandles of static fields)
    public static int staticVarHandle() throws ReflectiveOperationException {
        java.lang.invoke.VarHandle h = java.lang.invoke.MethodHandles.lookup().findStaticVarHandle(JDKModelTargets.class, "staticCounter", int.class);
        int old = (int) h.get();
        h.set(old + 4);
        boolean swapped = h.compareAndSet(old + 4, 9);
        int now = staticCounter;
        staticCounter = old;
        return now * 10 + (swapped ? 1 : 0);
    }

    // Unsafe.park and Unsafe.unpark: the permit of unpark lets park return
    public static int parkUnpark() {
        java.util.concurrent.locks.LockSupport.unpark(Thread.currentThread());
        java.util.concurrent.locks.LockSupport.park();
        return 1;
    }

    static sun.misc.Unsafe theUnsafe() throws ReflectiveOperationException {
        java.lang.reflect.Field f = sun.misc.Unsafe.class.getDeclaredField("theUnsafe");
        f.setAccessible(true);
        return (sun.misc.Unsafe) f.get(null);
    }

    // Unsafe.allocateMemory0, setMemory0, reallocateMemory0, copyMemory0 and freeMemory0
    public static int rawMemory() throws ReflectiveOperationException {
        sun.misc.Unsafe u = theUnsafe();
        long a = u.allocateMemory(8);
        u.setMemory(a, 8, (byte) 1);
        u.putInt(a + 4, 0x05060708);
        long b = u.reallocateMemory(a, 16);
        u.putLong(b + 8, 0x1122334455667788L);
        long c = u.allocateMemory(16);
        u.copyMemory(b, c, 16);
        int r = u.getByte(c) * 10 + (u.getInt(c + 4) == 0x05060708 ? 100 : 0) + (u.getByte(c + 8) == (byte) 0x88 ? 1000 : 0)
            + (u.getLong(c) == 0x0506070801010101L ? 10000 : 0);
        u.freeMemory(b);
        u.freeMemory(c);
        return r;
    }

    // Unsafe.copyMemory0 from an array to memory off the heap and back, and Unsafe.setMemory0 on an array
    public static int arrayMemory() throws ReflectiveOperationException {
        sun.misc.Unsafe u = theUnsafe();
        byte[] src = { 1, 2, 3, 4, 5, 6, 7, 8 };
        long a = u.allocateMemory(8);
        u.copyMemory(src, sun.misc.Unsafe.ARRAY_BYTE_BASE_OFFSET, null, a, 8);
        int[] dst = new int[2];
        u.copyMemory(null, a, dst, sun.misc.Unsafe.ARRAY_INT_BASE_OFFSET, 8);
        long[] filled = new long[1];
        u.setMemory(filled, sun.misc.Unsafe.ARRAY_LONG_BASE_OFFSET, 8, (byte) 2);
        u.freeMemory(a);
        return (dst[0] == 0x04030201 ? 1 : 0) + (dst[1] == 0x08070605 ? 10 : 0) + (filled[0] == 0x0202020202020202L ? 100 : 0);
    }

    static final class Uninitialized { static int value = 7; static int inits = 0; static { inits++; } }

    // Unsafe.staticFieldBase0, staticFieldOffset0, shouldBeInitialized0 and ensureClassInitialized0
    @SuppressWarnings({"deprecation", "removal"})
    public static int unsafeStaticField() throws ReflectiveOperationException {
        sun.misc.Unsafe u = theUnsafe();
        int before = u.shouldBeInitialized(Uninitialized.class) ? 1 : 0;
        u.ensureClassInitialized(Uninitialized.class);
        int after = u.shouldBeInitialized(Uninitialized.class) ? 1 : 0;
        java.lang.reflect.Field f = Uninitialized.class.getDeclaredField("value");
        Object base = u.staticFieldBase(f);
        long offset = u.staticFieldOffset(f);
        int v = u.getInt(base, offset);
        u.putInt(base, offset, 9);
        return before * 10000 + after * 1000 + v * 100 + Uninitialized.value * 10 + Uninitialized.inits;
    }

    // Class.getDeclaredMethods0 (Class.getMethods)
    public static int publicMethods() {
        return Plain.class.getMethods().length + Point.class.getMethods().length * 100;
    }

    // Class.getDeclaredConstructors0 (Class.newInstance)
    @SuppressWarnings("deprecation")
    public static int classNewInstance() throws ReflectiveOperationException {
        return ((Plain) Plain.class.newInstance()).value;
    }

    // Class.getProtectionDomain0
    public static int protectionDomain() {
        return Plain.class.getProtectionDomain() != null ? 1 : 0;
    }

    // NullPointerException.getExtendedNPEMessage of an exception that the VM did not throw
    public static int explicitNPEMessage() {
        return new NullPointerException().getMessage() == null ? 1 : 0;
    }

    // Class.getDeclaredMethods0 and getDeclaredConstructors0 (the enclosing method and constructor of local classes)
    static final class Encloser {
        final Class<?> local;
        Encloser() { class InConstructor { } local = InConstructor.class; }
    }

    public static int enclosingMembers() {
        class InMethod { }
        java.lang.reflect.Method m = InMethod.class.getEnclosingMethod();
        java.lang.reflect.Constructor<?> c = new Encloser().local.getEnclosingConstructor();
        return (m.getName().equals("enclosingMembers") ? 1 : 0) + (c.getDeclaringClass() == Encloser.class ? 10 : 0)
            + (InMethod.class.getEnclosingConstructor() == null ? 100 : 0);
    }

    // -------------------------------------------------------------------------------------------------------------
    // the file system (java.io streams, NIO files and channels), the stack walker, processes, time

    static java.io.File scratchFile(String name) {
        return new java.io.File(System.getProperty("java.io.tmpdir"), "sturdy-jdk-models-" + name);
    }

    // FileOutputStream.open0/write/writeBytes, FileInputStream.open0/read0/readBytes/available0/skip0/position0,
    // FileDescriptor.close0, UnixFileSystem.createDirectory0/rename0/delete0
    public static int fileStreams() throws java.io.IOException {
        java.io.File dir = scratchFile("streams");
        dir.mkdir();
        java.io.File f = new java.io.File(dir, "a.bin");
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f)) {
            out.write(7);
            out.write(new byte[] { 1, 2, 3, 4, 5 }, 1, 3);
        }
        try (java.io.FileOutputStream out = new java.io.FileOutputStream(f, true)) {
            out.write(new byte[] { 9, 9 });
        }
        int r;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            int first = in.read();
            int available = in.available();
            long skipped = in.skip(1);
            byte[] b = new byte[8];
            int n = in.read(b, 0, 8);
            r = first * 1000 + available * 100 + (int) skipped * 10 + n + b[0] * 10000 + (in.read() == -1 ? 100000 : 0);
        }
        java.io.File g = new java.io.File(dir, "b.bin");
        boolean renamed = f.renameTo(g);
        boolean deleted = g.delete() && dir.delete();
        return r + (renamed ? 1000000 : 0) + (deleted ? 10000000 : 0);
    }

    // FileInputStream of a file that does not exist and of a directory
    public static int fileStreamNotFound() {
        int r = 0;
        try { new java.io.FileInputStream("/sturdy-jdk-models-file-that-does-not-exist").close(); } catch (java.io.IOException e) { r += e instanceof java.io.FileNotFoundException ? 1 : 2; }
        try { new java.io.FileInputStream("/").close(); } catch (java.io.IOException e) { r += e.getMessage().endsWith("(Is a directory)") ? 10 : 20; }
        return r;
    }

    // RandomAccessFile.open0/write0/writeBytes0/seek0/getFilePointer/read0/readBytes0/length0/setLength0
    public static int randomAccessFile() throws java.io.IOException {
        java.io.File f = scratchFile("raf.bin");
        int r;
        try (java.io.RandomAccessFile raf = new java.io.RandomAccessFile(f, "rw")) {
            raf.setLength(0);
            raf.write(new byte[] { 1, 2, 3, 4 });
            raf.write(5);
            raf.seek(2);
            int b = raf.read();
            long pointer = raf.getFilePointer();
            raf.setLength(8);
            long length = raf.length();
            byte[] rest = new byte[8];
            int n = raf.read(rest);
            raf.setLength(2);
            r = b + (int) pointer * 10 + (int) length * 100 + n * 1000 + (int) raf.length() * 10000 + (int) raf.getFilePointer() * 100000;
        }
        f.delete();
        return r;
    }

    // the NIO file system (UnixNativeDispatcher: stat, open, mkdir, opendir/readdir, rename, unlink, rmdir) and file
    // channels (UnixFileDispatcherImpl: read, write, size, position, truncate)
    public static int nioFiles() throws java.io.IOException {
        java.nio.file.Path dir = java.nio.file.Paths.get(System.getProperty("java.io.tmpdir"), "sturdy-jdk-models-nio");
        java.nio.file.Files.createDirectories(dir);
        java.nio.file.Path a = dir.resolve("a.txt");
        java.nio.file.Files.write(a, new byte[] { 65, 66, 67 });
        byte[] read = java.nio.file.Files.readAllBytes(a);
        int r = read.length + read[2] * 10 + (java.nio.file.Files.isDirectory(dir) ? 1000 : 0) + (int) java.nio.file.Files.size(a) * 10000;
        int entries = 0;
        try (java.nio.file.DirectoryStream<java.nio.file.Path> ds = java.nio.file.Files.newDirectoryStream(dir)) {
            for (java.nio.file.Path p : ds) entries++;
        }
        try (java.nio.channels.FileChannel ch = java.nio.channels.FileChannel.open(a, java.nio.file.StandardOpenOption.READ, java.nio.file.StandardOpenOption.WRITE)) {
            ch.position(1);
            java.nio.ByteBuffer buf = java.nio.ByteBuffer.allocate(4);
            int n = ch.read(buf);
            ch.truncate(1);
            r += n * 100000 + (int) ch.size() * 1000000;
        }
        java.nio.file.Path b = dir.resolve("b.txt");
        java.nio.file.Files.move(a, b);
        boolean moved = !java.nio.file.Files.exists(a) && java.nio.file.Files.exists(b);
        java.nio.file.Files.delete(b);
        java.nio.file.Files.delete(dir);
        return r + entries * 100 + (moved ? 10000000 : 0) + (java.nio.file.Files.notExists(dir) ? 100000000 : 0);
    }

    // a NoSuchFileException from the errno of a system call (UnixException)
    public static int nioNoSuchFile() throws java.io.IOException {
        try {
            java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("/sturdy-jdk-models-file-that-does-not-exist"));
            return 0;
        } catch (java.nio.file.NoSuchFileException e) {
            return 1;
        }
    }

    static final class TopFrames implements java.util.function.Function<java.util.stream.Stream<StackWalker.StackFrame>, String> {
        @Override public String apply(java.util.stream.Stream<StackWalker.StackFrame> frames) {
            java.util.Iterator<StackWalker.StackFrame> it = frames.iterator();
            StackWalker.StackFrame top = it.next();
            StackWalker.StackFrame next = it.next();
            return top.getMethodName() + "," + next.getMethodName() + "," + top.getClassName() + "," + top.getFileName()
                + "," + (top.getLineNumber() > 0) + "," + (top.toStackTraceElement().getLineNumber() == top.getLineNumber());
        }
    }

    static String walkTop() { return StackWalker.getInstance().walk(new TopFrames()); }

    static Class<?> callerClass() { return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).getCallerClass(); }

    // AbstractStackWalker.callStackWalk/fetchStackFrames, StackTraceElement.initStackTraceElement
    public static int stackWalker() {
        String top = walkTop();
        return (top.equals("walkTop,stackWalker,sturdy.language.bytecode.programs.JDKModelTargets,JDKModelTargets.java,true,true") ? 1 : 0)
            + (callerClass() == JDKModelTargets.class ? 10 : 0);
    }

    // ProcessHandleImpl.initNative/getCurrentPid0/isAlive0/parent0
    public static int processHandle() {
        ProcessHandle current = ProcessHandle.current();
        return (current.pid() > 0 ? 1 : 0) + (current.isAlive() ? 10 : 0) + (current.parent().isPresent() ? 100 : 0);
    }

    // ProcessImpl.init/forkAndExec, ProcessHandleImpl.completion/destroy0: child processes with pipes to the parent
    // (input, output, error), a redirect of the output into a file, the merged error stream, and a destroyed child
    public static int processes() throws Exception {
        Process p = new ProcessBuilder("sh", "-c", "read x; echo got $x; echo err >&2; exit 3").start();
        p.getOutputStream().write("hello\n".getBytes());
        p.getOutputStream().close();
        String out = new String(p.getInputStream().readAllBytes()).trim();
        String err = new String(p.getErrorStream().readAllBytes()).trim();
        int exit = p.waitFor();
        java.io.File file = java.io.File.createTempFile("sturdy", ".txt");
        file.deleteOnExit();
        Process q = new ProcessBuilder("echo", "to file").redirectOutput(file).start();
        boolean exited = q.waitFor(10, java.util.concurrent.TimeUnit.SECONDS);
        String content = new String(java.nio.file.Files.readAllBytes(file.toPath())).trim();
        Process r = new ProcessBuilder("sh", "-c", "echo out; echo err >&2").redirectErrorStream(true).start();
        String merged = new String(r.getInputStream().readAllBytes()).trim();
        int rExit = r.onExit().get().exitValue();
        Process s = new ProcessBuilder("sleep", "60").start();
        s.destroy();
        int sExit = s.waitFor();
        boolean missing = false;
        try {
            new ProcessBuilder("/nonexistent/program").start();
        } catch (java.io.IOException e) {
            missing = true;
        }
        return (out.equals("got hello") ? 1 : 0) + (err.equals("err") ? 10 : 0) + (exit == 3 ? 100 : 0)
            + (exited && q.exitValue() == 0 && content.equals("to file") ? 1000 : 0)
            + (merged.equals("out\nerr") && rExit == 0 ? 10000 : 0) + (sExit == 143 && !s.isAlive() ? 100000 : 0)
            + (missing ? 1000000 : 0);
    }

    // the method handles of MethodHandles.Lookup, their invocation (invokeExact, invoke, invokeWithArguments) and
    // adaptation (asType, bindTo, the combinators of MethodHandles), LambdaMetafactory and StringConcatFactory
    public static int methodHandles() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        java.lang.invoke.MethodType mt = java.lang.invoke.MethodType.methodType(String.class, String.class);
        java.lang.invoke.MethodHandle concat = lookup.findVirtual(String.class, "concat", mt);
        int r = ((String) concat.invokeExact("a", "b")).equals("ab") ? 1 : 0;
        java.lang.invoke.MethodHandle parse = lookup.findStatic(Integer.class, "parseInt",
            java.lang.invoke.MethodType.methodType(int.class, String.class));
        Object boxed = parse.invoke("42");
        long widened = (long) parse.invoke("7");
        r += boxed.equals(42) && widened == 7L ? 10 : 0;
        try {
            Object o = parse.invokeExact("1");
        } catch (java.lang.invoke.WrongMethodTypeException e) {
            r += 100;
        }
        java.lang.invoke.MethodHandle sb = lookup.findConstructor(StringBuilder.class,
            java.lang.invoke.MethodType.methodType(void.class, String.class));
        java.lang.invoke.MethodHandle len = lookup.findVirtual(CharSequence.class, "length",
            java.lang.invoke.MethodType.methodType(int.class));
        java.lang.invoke.MethodHandle sbLen = java.lang.invoke.MethodHandles.filterReturnValue(sb,
            len.asType(java.lang.invoke.MethodType.methodType(int.class, StringBuilder.class)));
        r += (int) sbLen.invokeExact("abc") == 3 ? 1000 : 0;
        java.lang.invoke.MethodHandle bound = concat.bindTo("x");
        java.lang.invoke.MethodHandle inserted = java.lang.invoke.MethodHandles.insertArguments(concat, 1, "y");
        java.lang.invoke.MethodHandle dropped = java.lang.invoke.MethodHandles.dropArguments(bound, 0, int.class);
        java.lang.invoke.MethodHandle swapped = java.lang.invoke.MethodHandles.permuteArguments(concat, mt.appendParameterTypes(String.class).changeParameterType(0, String.class), 1, 0);
        r += ((String) bound.invokeExact("z")).equals("xz") && ((String) inserted.invokeExact("x")).equals("xy")
            && ((String) dropped.invokeExact(5, "w")).equals("xw") && ((String) swapped.invokeExact("1", "2")).equals("21") ? 10000 : 0;
        java.lang.invoke.MethodHandle safe = java.lang.invoke.MethodHandles.catchException(parse, NumberFormatException.class,
            java.lang.invoke.MethodHandles.dropArguments(java.lang.invoke.MethodHandles.constant(int.class, -1), 0, NumberFormatException.class, String.class));
        java.lang.invoke.MethodHandle isEmpty = lookup.findVirtual(String.class, "isEmpty", java.lang.invoke.MethodType.methodType(boolean.class));
        java.lang.invoke.MethodHandle guarded = java.lang.invoke.MethodHandles.guardWithTest(isEmpty,
            java.lang.invoke.MethodHandles.dropArguments(java.lang.invoke.MethodHandles.constant(int.class, 0), 0, String.class), safe);
        r += (int) safe.invokeExact("x") == -1 && (int) guarded.invokeExact("") == 0 && (int) guarded.invokeExact("9") == 9 ? 100000 : 0;
        java.lang.invoke.MethodHandle asList = lookup.findStatic(java.util.Arrays.class, "asList",
            java.lang.invoke.MethodType.methodType(java.util.List.class, Object[].class));
        Object list = asList.invoke("a", "b", "c");
        Object spread = concat.asSpreader(Object[].class, 2).invoke(new Object[]{"p", "q"});
        r += asList.isVarargsCollector() && list.equals(java.util.List.of("a", "b", "c")) && spread.equals("pq")
            && concat.invokeWithArguments("m", "n").equals("mn") ? 1000000 : 0;
        java.util.function.Function<String, Integer> length = (java.util.function.Function<String, Integer>)
            java.lang.invoke.LambdaMetafactory.metafactory(lookup, "apply", java.lang.invoke.MethodType.methodType(java.util.function.Function.class),
                java.lang.invoke.MethodType.methodType(Object.class, Object.class),
                lookup.findVirtual(String.class, "length", java.lang.invoke.MethodType.methodType(int.class)),
                java.lang.invoke.MethodType.methodType(Integer.class, String.class)).getTarget().invokeExact();
        String joined = (String) java.lang.invoke.StringConcatFactory.makeConcatWithConstants(lookup, "concat",
            java.lang.invoke.MethodType.methodType(String.class, int.class, String.class), "\u0001-\u0001!\u0002", ".").getTarget().invokeExact(3, "x");
        r += length.apply("four") == 4 && joined.equals("3-x!.") ? 10000000 : 0;
        try {
            lookup.findVirtual(String.class, "indexOfNonWhitespace", java.lang.invoke.MethodType.methodType(int.class));
        } catch (IllegalAccessException | NoSuchMethodException e) {
            r += 100000000;
        }
        return r;
    }

    // the methods, constructors and fields of the program that the method handles below refer to; handleCalls counts
    // their calls (the result of a target depends on the calls that the analysis must analyze)
    static int handleCalls;

    static final class HandleTarget {
        int value;
        private final int secret = 5;
        HandleTarget(int start) { value = start; handleCalls++; }
        int add(int d) { value += d; handleCalls += 10; return value; }
        static int twice(int x) { handleCalls += 100; return 2 * x; }
        String describe(String prefix, Object... rest) { handleCalls += 1000; return prefix + value + rest.length; }
        private int peek() { handleCalls += 10000; return secret; }
        @Override public String toString() { handleCalls += 100000; return "T" + value; }
    }

    static class HandleBase { String who() { return "base"; } }
    static final class HandleDerived extends HandleBase { @Override String who() { handleCalls += 1000000; return "derived"; } }

    static int square(int x) { handleCalls += 7; return x * x; }

    public interface IntOp { int apply(int x); }

    // method handles of methods, constructors and fields of the program (Lookup.find*, invokeExact, invoke with
    // conversions and varargs collection, bindTo, filterReturnValue, guardWithTest, catchException)
    public static int programMethodHandles() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        handleCalls = 0;
        java.lang.invoke.MethodHandle ctor = lookup.findConstructor(HandleTarget.class, java.lang.invoke.MethodType.methodType(void.class, int.class));
        HandleTarget t = (HandleTarget) ctor.invokeExact(3);
        java.lang.invoke.MethodHandle add = lookup.findVirtual(HandleTarget.class, "add", java.lang.invoke.MethodType.methodType(int.class, int.class));
        int r = (int) add.invokeExact(t, 4) == 7 ? 1 : 0;
        java.lang.invoke.MethodHandle twice = lookup.findStatic(HandleTarget.class, "twice", java.lang.invoke.MethodType.methodType(int.class, int.class));
        Object boxed = twice.invoke(Integer.valueOf(21));
        r += boxed.equals(42) ? 10 : 0;
        java.lang.invoke.MethodHandle getter = lookup.findGetter(HandleTarget.class, "value", int.class);
        java.lang.invoke.MethodHandle setter = lookup.findSetter(HandleTarget.class, "value", int.class);
        setter.invokeExact(t, 100);
        r += (int) getter.invokeExact(t) == 100 ? 100 : 0;
        java.lang.invoke.MethodHandle peek = lookup.findVirtual(HandleTarget.class, "peek", java.lang.invoke.MethodType.methodType(int.class));
        java.lang.invoke.MethodHandle bound = add.bindTo(t);
        r += (int) peek.invokeExact(t) == 5 && (int) bound.invokeExact(1) == 101 ? 1000 : 0;
        java.lang.invoke.MethodHandle describe = lookup.findVirtual(HandleTarget.class, "describe",
            java.lang.invoke.MethodType.methodType(String.class, String.class, Object[].class));
        r += ((String) describe.invoke(t, "v", "a", "b")).equals("v1012") ? 10000 : 0;
        java.lang.invoke.MethodHandle who = lookup.findVirtual(HandleBase.class, "who", java.lang.invoke.MethodType.methodType(String.class));
        r += ((String) who.invokeExact((HandleBase) new HandleDerived())).equals("derived") ? 100000 : 0;
        // twice, then add to t
        java.lang.invoke.MethodHandle filtered = java.lang.invoke.MethodHandles.filterReturnValue(twice, bound);
        r += (int) filtered.invokeExact(5) == 111 ? 1000000 : 0;
        try {
            int wrong = (int) add.invokeExact(t, (long) 1);
        } catch (java.lang.invoke.WrongMethodTypeException e) {
            r += 10000000;
        }
        return handleCalls == 1011231 ? r : -r;
    }

    // lambdas of LambdaMetafactory whose implementations are methods of the program (non-capturing, capturing,
    // generic interfaces with boxing), and the string concatenation of StringConcatFactory (which calls toString)
    @SuppressWarnings("unchecked")
    public static int programLambdas() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        handleCalls = 0;
        java.lang.invoke.MethodType intToInt = java.lang.invoke.MethodType.methodType(int.class, int.class);
        java.lang.invoke.MethodHandle impl = lookup.findStatic(JDKModelTargets.class, "square", intToInt);
        IntOp op = (IntOp) java.lang.invoke.LambdaMetafactory.metafactory(lookup, "apply",
            java.lang.invoke.MethodType.methodType(IntOp.class), intToInt, impl, intToInt).getTarget().invokeExact();
        int r = op.apply(7) == 49 ? 1 : 0;
        java.lang.invoke.MethodHandle add = lookup.findVirtual(HandleTarget.class, "add", intToInt);
        HandleTarget t = new HandleTarget(10);
        IntOp adder = (IntOp) java.lang.invoke.LambdaMetafactory.metafactory(lookup, "apply",
            java.lang.invoke.MethodType.methodType(IntOp.class, HandleTarget.class), intToInt, add, intToInt).getTarget().invokeExact(t);
        r += adder.apply(5) == 15 && t.value == 15 ? 10 : 0;
        java.util.function.Function<Integer, Integer> f = (java.util.function.Function<Integer, Integer>)
            java.lang.invoke.LambdaMetafactory.metafactory(lookup, "apply", java.lang.invoke.MethodType.methodType(java.util.function.Function.class),
                java.lang.invoke.MethodType.methodType(Object.class, Object.class), impl,
                java.lang.invoke.MethodType.methodType(Integer.class, Integer.class)).getTarget().invokeExact();
        r += f.apply(3) == 9 ? 100 : 0;
        String s = (String) java.lang.invoke.StringConcatFactory.makeConcatWithConstants(lookup, "concat",
            java.lang.invoke.MethodType.methodType(String.class, Object.class), "<\u0001>").getTarget().invokeExact((Object) t);
        r += s.equals("<T15>") ? 1000 : 0;
        return handleCalls == 100025 ? r : -r;
    }

    // method handles that the analysis does not know (they are returned by a library method without a model): their
    // invocation calls the methods of the program and writes the fields of the program that the handles refer to
    public static int unknownProgramHandles() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        handleCalls = 0;
        java.util.concurrent.atomic.AtomicReference<java.lang.invoke.MethodHandle> ref = new java.util.concurrent.atomic.AtomicReference<>(
            lookup.findStatic(JDKModelTargets.class, "square", java.lang.invoke.MethodType.methodType(int.class, int.class)));
        int r = (int) ref.get().invokeExact(6) == 36 ? 1 : 0;
        HandleTarget t = new HandleTarget(1);
        ref.set(lookup.findVirtual(HandleTarget.class, "add", java.lang.invoke.MethodType.methodType(int.class, int.class)));
        r += (int) ref.get().invokeExact(t, 2) == 3 ? 10 : 0;
        ref.set(lookup.findStaticSetter(JDKModelTargets.class, "handleCalls", int.class));
        ref.get().invokeExact(handleCalls + 1000);
        ref.set(lookup.findSetter(HandleTarget.class, "value", int.class));
        ref.get().invokeExact(t, 40);
        r += t.value == 40 ? 100 : 0;
        return handleCalls == 1018 ? r : -r;
    }

    // VM.getNanoTimeAdjustment (the system clock)
    public static int systemClock() {
        java.time.Instant now = java.time.Instant.now();
        return (now.getEpochSecond() > 1600000000L ? 1 : 0) + (now.getNano() < 1000000000 ? 10 : 0);
    }

    // the var handles that the JDK creates (the byte array views of MethodHandles.byteArrayViewVarHandle and their
    // copies with withInvokeExactBehavior), whose access methods call the implementations of the access modes
    public static int byteArrayViews() throws java.io.IOException {
        java.lang.invoke.VarHandle ints = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(int[].class, java.nio.ByteOrder.BIG_ENDIAN);
        java.lang.invoke.VarHandle longs = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(long[].class, java.nio.ByteOrder.LITTLE_ENDIAN);
        java.lang.invoke.VarHandle doubles = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(double[].class, java.nio.ByteOrder.BIG_ENDIAN);
        java.lang.invoke.VarHandle chars = java.lang.invoke.MethodHandles.byteArrayViewVarHandle(char[].class, java.nio.ByteOrder.LITTLE_ENDIAN).withInvokeExactBehavior();
        byte[] b = new byte[16];
        ints.set(b, 1, 0x01020304);
        longs.set(b, 8, 0x1122334455667788L);
        int r = (b[1] == 1 && b[4] == 4 ? 1 : 0) + ((int) ints.get(b, 1) == 0x01020304 ? 10 : 0)
            + ((long) longs.get(b, 8) == 0x1122334455667788L && b[8] == (byte) 0x88 ? 100 : 0)
            + ((char) chars.get(b, 2) == (char) 0x0302 ? 1000 : 0) + (chars.hasInvokeExactBehavior() ? 10000 : 0);
        // compareAndSet and getAndAdd need aligned indices
        boolean swapped = ints.compareAndSet(b, 4, (int) ints.get(b, 4), 7);
        int before = (int) ints.getAndAdd(b, 4, 5);
        doubles.set(b, 8, 2.5);
        r += (swapped && before == 7 && (int) ints.get(b, 4) == 12 ? 100000 : 0) + ((double) doubles.get(b, 8) == 2.5 ? 1000000 : 0);
        try { ints.get(b, 13); } catch (IndexOutOfBoundsException e) { r += 10000000; }
        // DataOutputStream and DataInputStream use jdk.internal.util.ByteArray (views with invoke exact behavior)
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.DataOutputStream out = new java.io.DataOutputStream(bytes);
        out.writeInt(-5); out.writeLong(1L << 40); out.writeShort(300); out.writeDouble(0.25);
        java.io.DataInputStream in = new java.io.DataInputStream(new java.io.ByteArrayInputStream(bytes.toByteArray()));
        boolean data = in.readInt() == -5 && in.readLong() == 1L << 40 && in.readShort() == 300 && in.readDouble() == 0.25;
        return data ? r : -r;
    }

    @java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)
    public @interface Tag {
        String value();
        int weight() default 3;
    }

    @Tag("tagged")
    static final class Tagged {
        @Tag(value = "field", weight = 7) int f;
    }

    // annotations are proxies (AnnotationParser.annotationForMap calls Proxy.newProxyInstance), whose methods call
    // AnnotationInvocationHandler.invoke
    public static int annotationProxies() throws NoSuchFieldException {
        Tag t = Tagged.class.getAnnotation(Tag.class);
        Tag f = Tagged.class.getDeclaredField("f").getAnnotation(Tag.class);
        return (t.value().equals("tagged") ? 1 : 0) + t.weight() * 10 + f.weight() * 100
            + (t.annotationType() == Tag.class ? 1000 : 0) + (t.equals(Tagged.class.getAnnotation(Tag.class)) ? 10000 : 0)
            + (t.equals(f) ? 0 : 100000) + (t.toString().contains("tagged") ? 1000000 : 0)
            + (java.lang.reflect.Proxy.isProxyClass(t.getClass()) ? 10000000 : 0);
    }

    public interface Greeter {
        String greet(String name);
        int count(int a, long b);
        default String twice(String name) { return greet(name) + greet(name); }
    }

    static final class RecordingHandler implements java.lang.reflect.InvocationHandler {
        final StringBuilder calls = new StringBuilder();
        @Override public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] args) {
            calls.append(method.getName()).append(args == null ? 0 : args.length).append(';');
            switch (method.getName()) {
                case "greet": return "hi " + args[0];
                case "count": return (Integer) args[0] + (int) (long) (Long) args[1];
                case "hashCode": return 42;
                case "equals": return proxy == args[0];
                default: return method.getDeclaringClass().getSimpleName();
            }
        }
    }

    // Proxy.newProxyInstance, isProxyClass and getInvocationHandler: the methods of a proxy (of the interface, its
    // default methods and hashCode, equals and toString) call the invocation handler
    public static int proxies() {
        RecordingHandler h = new RecordingHandler();
        Greeter g = (Greeter) java.lang.reflect.Proxy.newProxyInstance(Greeter.class.getClassLoader(), new Class<?>[] { Greeter.class }, h);
        int r = (g.greet("a").equals("hi a") ? 1 : 0) + g.count(3, 4L) * 10 + (g.twice("b").equals("Greeter") ? 100 : 0)
            + (g.hashCode() == 42 ? 1000 : 0) + (g.equals(g) ? 10000 : 0) + (g.toString().equals("Object") ? 100000 : 0)
            + (java.lang.reflect.Proxy.isProxyClass(g.getClass()) ? 1000000 : 0)
            + (java.lang.reflect.Proxy.getInvocationHandler(g) == h ? 10000000 : 0)
            + (g instanceof Runnable ? 0 : 100000000);
        return h.calls.toString().equals("greet1;count2;twice1;hashCode0;equals1;toString0;") ? r : -r;
    }

    // Proxy.getProxyClass: the proxy class has a constructor that takes the invocation handler. The analysis does not
    // track proxy classes (their instances are unknown objects, see AbstractReflectionModel), so the methods of the
    // instance are not called here (the proxies target calls the methods of proxies)
    @SuppressWarnings("deprecation")
    public static int proxyClass() throws ReflectiveOperationException {
        Class<?> c = java.lang.reflect.Proxy.getProxyClass(Greeter.class.getClassLoader(), Greeter.class);
        RecordingHandler h = new RecordingHandler();
        Greeter g = (Greeter) c.getConstructor(java.lang.reflect.InvocationHandler.class).newInstance(h);
        return (java.lang.reflect.Proxy.getInvocationHandler(g) == h ? 1 : 0) + (java.lang.reflect.Proxy.isProxyClass(c) ? 10 : 0)
            + (c == java.lang.reflect.Proxy.getProxyClass(Greeter.class.getClassLoader(), Greeter.class) ? 100 : 0)
            + (java.lang.reflect.Proxy.class.isAssignableFrom(c) ? 1000 : 0) + (Greeter.class.isAssignableFrom(c) ? 10000 : 0)
            + (java.lang.reflect.Modifier.isFinal(c.getModifiers()) ? 100000 : 0);
    }

    // the errors of proxies: classes that are not interfaces, null handlers, null results of primitive methods
    public static int proxyErrors() {
        int r = 0;
        try {
            java.lang.reflect.Proxy.newProxyInstance(Greeter.class.getClassLoader(), new Class<?>[] { String.class }, new RecordingHandler());
        } catch (IllegalArgumentException e) { r += 1; }
        try {
            java.lang.reflect.Proxy.newProxyInstance(Greeter.class.getClassLoader(), new Class<?>[] { Greeter.class }, null);
        } catch (NullPointerException e) { r += 10; }
        Greeter g = (Greeter) java.lang.reflect.Proxy.newProxyInstance(Greeter.class.getClassLoader(), new Class<?>[] { Greeter.class },
            (proxy, method, args) -> null);
        try { g.count(1, 2L); } catch (NullPointerException e) { r += 100; }
        try { java.lang.reflect.Proxy.getInvocationHandler("not a proxy"); } catch (IllegalArgumentException e) { r += 1000; }
        return r + (g.greet("x") == null ? 10000 : 0);
    }

    // a daemon thread may not run before the program ends
    public static int daemonThread() {
        Thread t = new Thread(new Counter());
        t.setDaemon(true);
        t.start();
        return t.isDaemon() ? 1 : 0;
    }

    // -------------------------------------------------------------------------------------------------------------
    // the methods of collections and maps that call functions of the program, and the factories of immutable
    // collections (the contents are summarized: AbstractCollection, AbstractMap)

    public static int listForEach() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(2));
        list.add(new Item(3));
        int[] sum = { 0 };
        list.forEach(i -> sum[0] += i.value());
        return sum[0];
    }

    public static int setForEachMethodReference() {
        Set<Item> set = new HashSet<>();
        set.add(new Item(4));
        List<Item> copy = new LinkedList<>();
        set.forEach(copy::add);
        return copy.get(0).value();
    }

    public static int iteratorForEachRemaining() {
        Deque<Item> deque = new ArrayDeque<>();
        deque.push(new Item(5));
        int[] sum = { 0 };
        deque.iterator().forEachRemaining(i -> sum[0] += i.value());
        return sum[0];
    }

    public static int collectionRemoveIf() {
        List<Item> list = new ArrayList<>(List.of(new Item(1), new Item(2), new Item(3)));
        list.removeIf(i -> i.value() % 2 == 1);
        return list.size() * 10 + list.get(0).value();
    }

    public static int listReplaceAll() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.replaceAll(i -> new Item(i.value() + 6));
        return list.get(0).value();
    }

    public static int listSortComparator() {
        List<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.add(new Item(9));
        ByValue byValue = new ByValue();
        list.sort(byValue);
        list.sort(null);
        return list.get(0).value() + (byValue.calls > 0 ? 10 : 0);
    }

    public static int collectionToArrayGenerator() {
        Set<Item> set = new TreeSet<>();
        set.add(new Item(8));
        Item[] items = set.toArray(Item[]::new);
        return items[0].value();
    }

    public static int mapForEach() {
        Map<Item, Item> map = new TreeMap<>();
        map.put(new Item(1), new Item(2));
        int[] sum = { 0 };
        map.forEach((k, v) -> sum[0] += k.value() * 10 + v.value());
        return sum[0];
    }

    public static int mapReplaceAll() {
        Map<String, Item> map = new HashMap<>();
        map.put("a", new Item(1));
        map.replaceAll((k, v) -> new Item(v.value() + k.length() + 1));
        return map.get("a").value();
    }

    public static int mapComputeIfAbsent() {
        Map<String, List<Item>> map = new HashMap<>();
        map.computeIfAbsent("a", k -> new ArrayList<>()).add(new Item(3));
        map.computeIfAbsent("a", k -> new ArrayList<>()).add(new Item(4));
        int sum = 0;
        for (Item i : map.get("a")) sum += i.value();
        return sum;
    }

    public static int mapComputeIfPresentCompute() {
        Map<Item, Item> map = new java.util.concurrent.ConcurrentHashMap<>();
        Item key = new Item(1);
        Item absent = map.computeIfPresent(key, (k, v) -> new Item(100));
        map.compute(key, (k, v) -> v == null ? new Item(2) : new Item(v.value() + 1));
        map.computeIfPresent(key, (k, v) -> new Item(v.value() * 10));
        return map.get(key).value() + (absent == null ? 1 : 0);
    }

    public static int mapMerge() {
        Map<String, Item> map = new LinkedHashMap<>();
        map.merge("a", new Item(2), (a, b) -> new Item(a.value() + b.value()));
        map.merge("a", new Item(5), (a, b) -> new Item(a.value() + b.value()));
        return map.get("a").value();
    }

    public static int mapReplaceRemove() {
        Map<String, Item> map = new Hashtable<>();
        Item one = new Item(1);
        map.put("a", one);
        Item old = map.replace("a", new Item(2));
        boolean replaced = map.replace("a", new Item(2), new Item(3));
        boolean removed = map.remove("a", new Item(4));
        return old.value() + (replaced ? 10 : 0) + (removed ? 100 : 0) + map.get("a").value() * 1000;
    }

    public static int immutableListOf() {
        List<Item> list = List.of(new Item(1), new Item(2));
        List<Item> varargs = List.of(new Item(1), new Item(2), new Item(3), new Item(4), new Item(5), new Item(6),
            new Item(7), new Item(8), new Item(9), new Item(10), new Item(11));
        List<Item> copy = List.copyOf(list);
        int r = list.get(1).value() + varargs.get(10).value() + copy.get(0).value();
        try { list.add(new Item(3)); } catch (UnsupportedOperationException e) { r += 100; }
        try { List.of(new Item(1), null); } catch (NullPointerException e) { r += 1000; }
        return r;
    }

    public static int immutableSetOf() {
        Set<Item> set = Set.of(new Item(4));
        int r = set.iterator().next().value();
        try { Set.of(new Item(1), new Item(1)); } catch (IllegalArgumentException e) { r += 10; }
        return r + Set.copyOf(set).iterator().next().value() * 100;
    }

    public static int immutableMapOf() {
        Map<String, Item> map = Map.of("a", new Item(1), "b", new Item(2));
        Map<Item, Item> entries = Map.ofEntries(Map.entry(new Item(3), new Item(4)));
        Map<Item, Item> copy = Map.copyOf(entries);
        int r = map.get("b").value();
        for (Map.Entry<Item, Item> e : copy.entrySet()) r += e.getKey().value() * 10 + e.getValue().value() * 100;
        try { map.put("c", new Item(5)); } catch (UnsupportedOperationException e) { r += 1000; }
        return r;
    }

    static final class Two<A, B> {
        final A first; final B second;
        Two(A a, B b) { first = a; second = b; }
        static <A, B> Two<A, B> of(A a, B b) { return new Two<>(a, b); }
    }

    // two lists in a pair of the program, as jgrapht's TwoLayeredBipartiteLayout2D.computePartitions
    public static int listsInPair() {
        List<Item> left = new ArrayList<>();
        List<Item> right = new ArrayList<>();
        Set<Item> part = new HashSet<>(List.of(new Item(1), new Item(2)));
        left.addAll(part);
        right.addAll(Set.of(new Item(5)));
        left.sort(Comparator.naturalOrder());
        right.sort(Comparator.naturalOrder());
        Two<List<Item>, List<Item>> p = Two.of(left, right);
        return p.first.get(0).value() + (p.second.isEmpty() ? 100 : p.second.get(0).value() * 10);
    }

    // the minimum and maximum of an unmodifiable view of the key set of a map, as jgrapht's vertexSet
    public static int minMaxOfKeySetView() {
        Map<Integer, Item> vertices = new LinkedHashMap<>();
        vertices.put(3, new Item(3));
        vertices.put(1, new Item(1));
        vertices.put(7, new Item(7));
        Set<Integer> view = java.util.Collections.unmodifiableSet(vertices.keySet());
        Integer min = java.util.Collections.min(view);
        Integer max = java.util.Collections.max(view);
        return min * 10 + max + vertices.get(min).value() * 100;
    }

    public static int minMaxOfSet() {
        Set<Item> items = new HashSet<>(List.of(new Item(4), new Item(2)));
        return java.util.Collections.min(items).value() * 10 + java.util.Collections.max(items).value();
    }

    // -------------------------------------------------------------------------------------------------------------
    // strings computed by the methods of String, the strings of primitive values and boxes, enums, identity and printing

    public static int stringTrim() {
        String exact = ("  a" + zero + " ").trim();
        String kept = ("x" + opaque("y") + "z").trim();
        String cut = (" x" + opaque("y") + "z ").trim();
        return (exact.equals("a0") ? 1 : 0) + (kept.startsWith("x") && kept.endsWith("z") ? 2 : 0) + (cut.equals("xyz") ? 4 : 0) +
            ("".trim().isEmpty() ? 8 : 0);
    }
    public static int stringCaseConversion() {
        String upper = ("Pre" + opaque("x")).toUpperCase();
        return ("AbC".toLowerCase().equals("abc") ? 1 : 0) + ("aBc".toUpperCase().equals("ABC") ? 2 : 0) +
            (upper.startsWith("PRE") ? 4 : 0) + (("İx" + zero).toLowerCase().length() > 2 ? 8 : 0);
    }
    public static int stringReplace() {
        String chars = "a-b-" + opaque("c-");
        int npe = 0;
        try { "abc".replace(null, "x"); } catch (NullPointerException e) { npe = 8; }
        return ("a-b".replace('-', '+').equals("a+b") ? 1 : 0) + (chars.replace('-', '+').startsWith("a+b+") ? 2 : 0) +
            ("aXbX".replace("X", "yy").length() == 6 ? 4 : 0) + npe;
    }
    public static int stringCharAt() {
        int oob = 0;
        try { "abc".charAt(zero + 3); } catch (StringIndexOutOfBoundsException e) { oob = 100; }
        try { opaque("").charAt(0); } catch (StringIndexOutOfBoundsException e) { oob += 1000; }
        return "abc".charAt(1) - 'a' + ("pre" + opaque("q")).charAt(2) - 'e' + oob;
    }
    public static int stringIndexOf() {
        String s = "ab" + opaque("bc");
        return "hello".indexOf('l') + "hello".indexOf("lo") * 10 + s.indexOf('b') * 100 + (s.contains("ab") ? 1000 : 0) +
            ("ABC".equalsIgnoreCase("abc") ? 10000 : 0) + ("x".equalsIgnoreCase(null) ? 100000 : 0) + (s.contains(new StringBuilder("cb")) ? 1000000 : 0);
    }
    public static int stringSplit() {
        String[] parts = "a,b,,c".split(",");
        String[] limited = "a,b,c".split(",", 2);
        String[] unknown = (opaque("y,x") + ",z").split(",");
        int invalid = 0;
        try { "a(b".split("("); } catch (java.util.regex.PatternSyntaxException e) { invalid = 1000; }
        return parts.length + limited.length * 10 + unknown.length * 100 + invalid + (parts[3].equals("c") ? 10000 : 0) +
            (unknown[1].length() == 1 ? 100000 : 0);
    }
    public static int stringArrays() {
        char[] chars = ("x" + opaque("yz")).toCharArray();
        byte[] bytes = "ab".getBytes();
        return "abc".toCharArray().length + chars[0] - 'x' + chars.length * 10 + bytes.length * 100 + bytes[1];
    }
    public static int primitiveStrings() {
        Integer box = 7;
        Object b = Boolean.TRUE;
        return (Integer.toString(12).equals("12") ? 1 : 0) + (Long.toString(3L).equals("3") ? 2 : 0) + (Boolean.toString(true).equals("true") ? 4 : 0) +
            (Character.toString('c').equals("c") ? 8 : 0) + (Double.toString(1.5).equals("1.5") ? 16 : 0) + (box.toString().equals("7") ? 32 : 0) +
            (b.toString().equals("true") ? 64 : 0) + (Integer.toHexString(255).equals("ff") ? 128 : 0) + (Long.toBinaryString(5L).equals("101") ? 256 : 0) +
            (Integer.toHexString(-1).length() == 8 ? 512 : 0) + (Integer.toOctalString(zero + 8).equals("10") ? 1024 : 0) +
            (Short.toString((short) 4).equals("4") ? 2048 : 0) + (Float.toString(0.5f).equals("0.5") ? 4096 : 0);
    }

    enum Hue { RED, GREEN, BLUE }

    enum Form {
        CIRCLE, SQUARE;
        @Override public String toString() { return "shape " + ordinal(); }
    }

    public static int enumNames() {
        Hue c = Hue.values()[zero + 1];
        int code;
        switch (c) {
            case RED: code = 1; break;
            case GREEN: code = 2; break;
            default: code = 3;
        }
        return (Hue.GREEN.name().equals("GREEN") ? 1 : 0) + (Hue.BLUE.toString().equals("BLUE") ? 2 : 0) + Hue.BLUE.ordinal() * 4 +
            (c.equals(Hue.GREEN) ? 16 : 0) + (Form.SQUARE.toString().equals("shape 1") ? 32 : 0) + code * 100 +
            (Hue.valueOf("RED") == Hue.RED ? 1000 : 0) + (c.name().length() == 5 ? 10000 : 0);
    }
    public static int objectEquals() {
        Plain p = new Plain();
        Object other = new Plain();
        return (p.equals(p) ? 1 : 0) + (p.equals(other) ? 2 : 0) + (p.equals(null) ? 4 : 0);
    }

    static final class Counted {
        static int calls = 0;
        @Override public String toString() { calls++; return "counted"; }
    }

    public static int printStreams() {
        Counted.calls = 0;
        System.out.println(new Counted());
        System.out.print((Object) new Counted());
        System.out.println();
        java.io.PrintStream out = System.out.printf("%s %d%n", new Counted(), 3);
        int npe = 0;
        try { System.out.println((char[]) null); } catch (NullPointerException e) { npe = 100; }
        return Counted.calls + (out == System.out ? 10 : 0) + npe;
    }

    static final class Eq {
        static int equalsCalls = 0, hashCalls = 0;
        final int v;
        Eq(int v) { this.v = v; }
        @Override public boolean equals(Object o) { equalsCalls++; return o instanceof Eq && ((Eq) o).v == v; }
        @Override public int hashCode() { hashCalls++; return v; }
        int value() { return v; }
    }

    // toString of collections, maps and entries calls toString of the contents, which stay known
    public static int collectionStrings() {
        Counted.calls = 0;
        java.util.List<Counted> list = new java.util.ArrayList<>();
        list.add(new Counted());
        java.util.Map<String, Counted> map = new java.util.HashMap<>();
        map.put("k", new Counted());
        java.util.List<java.util.List<Counted>> nested = new java.util.ArrayList<>();
        nested.add(list);
        String s = list.toString() + map.toString() + nested + map.entrySet().iterator().next();
        return Counted.calls * 100 + s.length() + (list.get(0).toString().equals("counted") ? 1000 : 0) +
            (map.get("k").toString().length() == 7 ? 10000 : 0);
    }

    // equals and hashCode of collections, maps and entries call equals and hashCode of the contents
    public static int collectionEquality() {
        Eq.equalsCalls = 0;
        Eq.hashCalls = 0;
        java.util.List<Eq> a = new java.util.ArrayList<>(java.util.List.of(new Eq(1), new Eq(2)));
        java.util.List<Eq> b = new java.util.LinkedList<>();
        b.add(new Eq(1));
        b.add(new Eq(2));
        java.util.Set<Eq> s1 = new java.util.HashSet<>(a);
        java.util.Set<Eq> s2 = new java.util.HashSet<>(b);
        java.util.Map<Eq, Eq> m1 = new java.util.HashMap<>();
        m1.put(new Eq(3), new Eq(4));
        java.util.Map<Eq, Eq> m2 = new java.util.TreeMap<>((x, y) -> x.v - y.v);
        m2.put(new Eq(3), new Eq(4));
        java.util.List<java.util.List<Eq>> n1 = new java.util.ArrayList<>();
        n1.add(a);
        java.util.List<java.util.List<Eq>> n2 = new java.util.ArrayList<>();
        n2.add(b);
        int r = (a.equals(b) ? 1 : 0) + (s1.equals(s2) ? 2 : 0) + (m1.equals(m2) ? 4 : 0) + (n1.equals(n2) ? 8 : 0) +
            (a.equals(null) ? 16 : 0) + (a.hashCode() == b.hashCode() ? 32 : 0) + (m1.hashCode() == m2.hashCode() ? 64 : 0);
        java.util.Map.Entry<Eq, Eq> e = m1.entrySet().iterator().next();
        r += (e.equals(m2.entrySet().iterator().next()) ? 128 : 0) + (e.hashCode() != 0 ? 256 : 0);
        return r + (Eq.equalsCalls > 0 ? 1000 : 0) + (Eq.hashCalls > 0 ? 2000 : 0) + a.get(1).value() * 10000 + b.get(0).value() * 100000;
    }

    // EnumMap: the constructors and put with the type of the keys
    public static int enumMaps() {
        java.util.EnumMap<Hue, Eq> map = new java.util.EnumMap<>(Hue.class);
        map.put(Hue.RED, new Eq(5));
        java.util.Map<Hue, Eq> view = map;
        view.put(Hue.GREEN, new Eq(6));
        java.util.EnumMap<Hue, Eq> copy = new java.util.EnumMap<>(map);
        int npe = 0;
        try { new java.util.EnumMap<Hue, Eq>((Class<Hue>) null); } catch (NullPointerException ex) { npe = 1000; }
        return map.get(Hue.RED).value() + copy.get(Hue.GREEN).value() * 10 + copy.size() * 100 + npe;
    }

    enum Planet {
        MERCURY { int moons() { return 0; } }, EARTH { int moons() { return 1; } }, MARS { int moons() { return 2; } };
        abstract int moons();
    }

    // EnumSet: the factories, whose elements are the constants of the enum
    public static int enumSets() {
        int r = 0;
        for (Planet p : java.util.EnumSet.allOf(Planet.class)) r += p.moons();
        java.util.EnumSet<Planet> none = java.util.EnumSet.noneOf(Planet.class);
        none.add(Planet.MARS);
        for (Planet p : none) r += p.moons() * 10;
        for (Planet p : java.util.EnumSet.of(Planet.EARTH, Planet.MARS)) r += p.moons() * 100;
        for (Planet p : java.util.EnumSet.range(Planet.MERCURY, Planet.EARTH)) r += p.moons() * 1000;
        for (Planet p : java.util.EnumSet.copyOf(java.util.List.of(Planet.MARS))) r += p.moons() * 10000;
        int npe = 0;
        try { java.util.EnumSet.of((Planet) null); } catch (NullPointerException e) { npe = 100000; }
        return r + npe;
    }

    // subclasses of collection classes in the program: without overridden methods, their contents are summarized
    static class Line extends java.util.ArrayList<Eq> {
        final String name;
        Line(String name) { super(4); this.name = name; }
        void enqueue(Eq e) { add(e); }
        Eq front() { return get(0); }
        void dequeue() { remove(0); }
    }

    static class Registry extends java.util.HashMap<String, Eq> {
        int registrations = 0;
        void register(String k, Eq e) { registrations++; put(k, e); }
    }

    public static int collectionSubclasses() {
        Line line = new Line("up");
        line.enqueue(new Eq(1));
        line.enqueue(new Eq(2));
        int r = line.front().value() + line.size() * 10 + line.name.length() * 100;
        line.dequeue();
        r += line.front().value() * 1000;
        for (Eq e : line) r += e.value() * 10000;
        java.util.List<Line> lines = new java.util.ArrayList<>();
        lines.add(line);
        java.util.List<Eq> copy = new java.util.ArrayList<>(lines.get(0));
        r += copy.get(0).value() * 100000;
        Registry reg = new Registry();
        reg.register("a", new Eq(3));
        for (java.util.Map.Entry<String, Eq> en : reg.entrySet()) r += en.getValue().value() * 1000000 + en.getKey().length();
        r += reg.registrations * 10000000;
        r += reg.toString().length() + (line.equals(copy) ? 3 : 0) + line.hashCode();
        return r;
    }

    // Arrays.copyOf and copyOfRange: a new array with the elements of the original, padded with the default value
    public static int arraysCopyOf() {
        Item[] items = { new Item(1), new Item(2) };
        Item[] longer = java.util.Arrays.copyOf(items, 3);
        Item[] shorter = java.util.Arrays.copyOf(items, 1);
        int[] ints = java.util.Arrays.copyOf(new int[] { 7, 8 }, 4);
        Object[] objects = java.util.Arrays.copyOf(new Object[] { new Item(5) }, 1, Item[].class);
        int r = longer[1].value() + longer.length * 10 + (longer[2] == null ? 100 : 0) + shorter[0].value() * 1000
            + ints[1] * 10000 + ints[3] + ((Item) objects[0]).value() * 100000;
        int neg = 0;
        try { java.util.Arrays.copyOf(items, -1); } catch (NegativeArraySizeException e) { neg = 1000000; }
        int store = 0;
        try { java.util.Arrays.copyOf(new Object[] { "s" }, 1, Item[].class); } catch (ArrayStoreException e) { store = 2000000; }
        return r + neg + store;
    }

    public static int arraysCopyOfRange() {
        Item[] items = { new Item(1), new Item(2), new Item(3) };
        Item[] mid = java.util.Arrays.copyOfRange(items, 1, 4);
        char[] chars = java.util.Arrays.copyOfRange(new char[] { 'a', 'b', 'c' }, 0, 2);
        Object[] objects = java.util.Arrays.copyOfRange(new Object[] { new Item(4), new Item(5) }, 1, 2, Item[].class);
        int r = mid[0].value() + mid.length * 10 + (mid[2] == null ? 100 : 0) + chars[1] * 1000 + ((Item) objects[0]).value();
        int bounds = 0;
        try { java.util.Arrays.copyOfRange(items, 4, 5); } catch (ArrayIndexOutOfBoundsException e) { bounds = 1000000; }
        int arg = 0;
        try { java.util.Arrays.copyOfRange(items, 2, 1); } catch (IllegalArgumentException e) { arg = 2000000; }
        return r + bounds + arg;
    }

    // Vector.copyInto: writes the elements into the array
    public static int vectorCopyInto() {
        java.util.Vector<Item> v = new java.util.Vector<>();
        v.add(new Item(3));
        v.add(new Item(4));
        Item[] target = new Item[2];
        v.copyInto(target);
        int small = 0;
        try { v.copyInto(new Item[1]); } catch (IndexOutOfBoundsException e) { small = 1000; }
        return target[0].value() + target[1].value() * 10 + small;
    }

    // Properties: the String values of getProperty and setProperty (other values are not properties)
    public static int properties() {
        java.util.Properties p = new java.util.Properties();
        p.setProperty("a", "alpha");
        Object old = p.setProperty("a", "aleph");
        p.put("item", new Item(1));
        int r = p.getProperty("a").length() + (p.getProperty("missing") == null ? 10 : 0)
            + p.getProperty("missing", "dflt").length() * 100 + (p.getProperty("item") == null ? 1000 : 0)
            + ((String) old).length() * 10000;
        int npe = 0;
        try { p.setProperty("b", null); } catch (NullPointerException e) { npe = 100000; }
        return r + npe;
    }

    // Class.getEnumConstants: the constants of an enum (a new array of values()), null for other classes
    public static int enumConstants() {
        int r = 0;
        for (Planet p : Planet.class.getEnumConstants()) r += p.moons();
        Planet[] constants = Planet.class.getEnumConstants();
        constants[0] = Planet.MARS;
        r += Planet.class.getEnumConstants()[0].moons() * 10;
        r += (String.class.getEnumConstants() == null ? 100 : 0) + (int[].class.getEnumConstants() == null ? 1000 : 0);
        return r;
    }

    // a program enum with more than 64 constants: EnumSet uses JumboEnumSet
    enum Many { C0, C1, C2, C3, C4, C5, C6, C7, C8, C9, C10, C11, C12, C13, C14, C15, C16, C17, C18, C19, C20, C21, C22, C23, C24, C25, C26, C27, C28, C29, C30, C31, C32, C33, C34, C35, C36, C37, C38, C39, C40, C41, C42, C43, C44, C45, C46, C47, C48, C49, C50, C51, C52, C53, C54, C55, C56, C57, C58, C59, C60, C61, C62, C63, C64, C65, C66, C67, C68, C69 }

    public static int jumboEnumSets() {
        java.util.EnumSet<Many> all = java.util.EnumSet.allOf(Many.class);
        java.util.EnumSet<Many> some = java.util.EnumSet.of(Many.C1, Many.C66);
        int r = 0;
        for (Many m : some) r += m.ordinal();
        return r + all.size() * 1000 + (all.containsAll(some) ? 1000000 : 0);
    }

    // sorting with a null comparator: the natural order (Comparable.compareTo of the elements)
    public static int sortWithNullComparator() {
        Item.compareCalls = 0;
        java.util.List<Item> list = new java.util.ArrayList<>(java.util.List.of(new Item(3), new Item(1), new Item(2)));
        list.sort(null);
        java.util.List<Item> other = new java.util.ArrayList<>(java.util.List.of(new Item(6), new Item(5)));
        java.util.Collections.sort(other, null);
        Item[] array = { new Item(9), new Item(8) };
        java.util.Arrays.sort(array, null);
        return list.get(0).value() + other.get(0).value() * 10 + array[0].value() * 100 + (Item.compareCalls > 0 ? 1000 : 0);
    }

    // a subclass of a collection class in the program that overrides a method that the class calls on itself: the
    // analysis calls the override (LinkedHashMap.put calls removeEldestEntry)
    static class Lru extends java.util.LinkedHashMap<String, Item> {
        int checks = 0;
        @Override protected boolean removeEldestEntry(java.util.Map.Entry<String, Item> eldest) {
            checks++;
            return size() > 2 && eldest.getValue().value() > 0;
        }
    }

    public static int overriddenSelfCall() {
        Lru lru = new Lru();
        lru.put("a", new Item(1));
        lru.put("b", new Item(2));
        lru.put("c", new Item(3));
        int r = 0;
        for (Item i : lru.values()) r += i.value();
        return r + lru.checks * 100 + lru.size() * 1000;
    }

    // -------------------------------------------------------------------------------------------------------------
    // summaries of library methods (analyses.LibrarySummaries): their exceptions and the methods of the program
    // that they call

    static final class Shown {
        static int shown = 0;
        final int v;
        Shown(int v) { this.v = v; }
        @Override public String toString() { shown++; return "S" + v; }
        @Override public int hashCode() { shown += 10; return v; }
        @Override public boolean equals(Object o) { shown += 100; return o instanceof Shown && ((Shown) o).v == v; }
    }

    static final class Faulty extends RuntimeException {
        static int causes = 0;
        Faulty() { super("failing"); }
        @Override public String toString() { causes++; return "Faulty!"; }
        @Override public synchronized Throwable getCause() { causes += 10; return null; }
    }

    // the constructors of exceptions with a cause call toString of the cause; AssertionError(Object) of the detail
    public static int throwableConstructors() {
        Shown.shown = 0;
        Faulty.causes = 0;
        RuntimeException wrapped = new RuntimeException(new Faulty());
        AssertionError error = new AssertionError((Object) new Shown(3));
        IllegalStateException withMessage = new IllegalStateException("m", new Faulty());
        int r = wrapped.getMessage().length() + error.getMessage().length() * 10 + withMessage.getMessage().length() * 100;
        return r + Faulty.causes * 1000 + Shown.shown * 10000 + (wrapped.getCause() instanceof Faulty ? 100000 : 0);
    }

    // printStackTrace prints toString of the throwable and its causes (getCause, which the program overrides)
    public static int printStackTraces() {
        Faulty.causes = 0;
        java.io.StringWriter out = new java.io.StringWriter();
        new Faulty().printStackTrace(new java.io.PrintWriter(out));
        int npe = 0;
        try { new Faulty().printStackTrace((java.io.PrintWriter) null); } catch (NullPointerException e) { npe = 1000; }
        return (out.toString().startsWith("Faulty!") ? 1 : 0) + Faulty.causes * 10 + npe;
    }

    public static int throwableAccessors() {
        IllegalStateException e = new IllegalStateException("x");
        int r = e.getMessage().length() + (e.getCause() == null ? 10 : 0) + e.getSuppressed().length * 100;
        e.addSuppressed(new RuntimeException());
        e.initCause(new RuntimeException("c"));
        int self = 0;
        try { e.addSuppressed(e); } catch (IllegalArgumentException ex) { self = 1000; }
        int again = 0;
        try { e.initCause(null); } catch (IllegalStateException ex) { again = 10000; }
        int npe = 0;
        try { e.setStackTrace(null); } catch (NullPointerException ex) { npe = 100000; }
        return r + self + again + npe + e.getSuppressed().length * 1000000;
    }

    // String.format calls toString of the arguments (and hashCode for %h)
    public static int stringFormat() {
        Shown.shown = 0;
        String s = String.format("%s-%h", new Shown(1), new Shown(2));
        String t = String.format(java.util.Locale.ROOT, "%s", new Shown(3));
        String u = "%s!".formatted(new Shown(4));
        int bad = 0;
        try { String.format("%d", "x"); } catch (java.util.IllegalFormatException e) { bad = 1000; }
        int npe = 0;
        try { String.format((String) null); } catch (NullPointerException e) { npe = 10000; }
        return s.length() + t.length() * 10 + u.length() * 100 + bad + npe + Shown.shown * 100000;
    }

    public static int stringConstructors() {
        char[] chars = { 'a', 'b', 'c' };
        int r = new String(chars).length() + String.valueOf(chars, 1, 2).length() * 10 + String.copyValueOf(chars).length() * 100
            + new String(new byte[] { 65, 66 }).length() * 1000 + new String(new StringBuilder("xy")).length() * 10000;
        int bounds = 0;
        try { new String(chars, 2, 5); } catch (IndexOutOfBoundsException e) { bounds = 100000; }
        int npe = 0;
        try { new String((char[]) null); } catch (NullPointerException e) { npe = 1000000; }
        return r + bounds + npe + new String().length();
    }

    public static int stringOperations() {
        Shown.shown = 0;
        int r = "b".compareTo("a") + "abc".compareToIgnoreCase("ABD") * 10;
        r += String.join(",", "a", "b").length() * 100 + String.join("-", java.util.List.of("x", "y", "z")).length() * 1000;
        r += ("a1b2".matches("[a-z0-9]+") ? 10000 : 0) + "a1b2".replaceAll("[0-9]", "").length() * 100000
            + "aa".replaceFirst("a", "b").length() + "ab".repeat(3).length() * 1000000;
        int bad = 0;
        try { "x".matches("("); } catch (java.util.regex.PatternSyntaxException e) { bad = 10000000; }
        int neg = 0;
        try { "x".repeat(-1); } catch (IllegalArgumentException e) { neg = 20000000; }
        int npe = 0;
        try { "x".compareTo(null); } catch (NullPointerException e) { npe = 40000000; }
        return r + bad + neg + npe + (" x ".strip() + " x".stripLeading() + "x ".stripTrailing()).length() + (" ".isBlank() ? 1 : 0)
            + "A".toLowerCase().length() + "a".toUpperCase().length() + "i".intern().length();
    }

    public static int boxedValues() {
        int r = Integer.divideUnsigned(7, 2) + Long.remainderUnsigned(7L, 4L) == 3 ? 1 : 0;
        int div = 0;
        try { Integer.divideUnsigned(1, 0); } catch (ArithmeticException e) { div = 10; }
        int cp = 0;
        try { Character.toChars(-1); } catch (IllegalArgumentException e) { cp = 100; }
        r += Character.toChars(65).length * 1000 + Character.toString(66).length() * 10000 + Integer.hashCode(3) + Double.compare(1.0, 2.0);
        r += (Integer.valueOf(3).equals(3) ? 100000 : 0) + Integer.valueOf(3).compareTo(4);
        int npe = 0;
        try { Integer.valueOf(3).compareTo(null); } catch (NullPointerException e) { npe = 1000000; }
        int nfe = 0;
        try { new Integer("x"); } catch (NumberFormatException e) { nfe = 10000000; }
        try { new Double("y"); } catch (NumberFormatException e) { nfe += 20000000; }
        r += new Long("5").intValue() + new Float("1.5").intValue() + (new Boolean("true") ? 1 : 0) + (Boolean.parseBoolean("TRUE") ? 1 : 0);
        return r + div + cp + npe + nfe;
    }

    public static int mathOperations() {
        int r = Math.addExact(1, 2) + Math.floorDiv(7, 2) * 10 + Math.floorMod(-7, 3) * 100 + (int) StrictMath.floorDiv(9L, 4L) * 1000
            + Math.abs(-4) + (int) Math.sqrt(16.0) + (int) Math.ceil(0.5);
        int overflow = 0;
        try { Math.multiplyExact(Integer.MAX_VALUE, 2); } catch (ArithmeticException e) { overflow = 10000; }
        int zero = 0;
        try { Math.floorMod(1, 0); } catch (ArithmeticException e) { zero = 100000; }
        return r + overflow + zero;
    }

    public static int systemAndRuntime() {
        int r = (System.getProperty("line.separator") != null ? 1 : 0) + (System.getProperty("no.such.property", "d").length() * 10)
            + System.lineSeparator().length() * 100 + (Runtime.getRuntime().availableProcessors() > 0 ? 1000 : 0)
            + (Runtime.getRuntime().maxMemory() > 0 ? 10000 : 0) + (System.currentTimeMillis() > 0 ? 100000 : 0);
        int empty = 0;
        try { System.getProperty(""); } catch (IllegalArgumentException e) { empty = 1000000; }
        int npe = 0;
        try { System.getProperty(null); } catch (NullPointerException e) { npe = 10000000; }
        int link = 0;
        try { System.loadLibrary("no-such-library"); } catch (UnsatisfiedLinkError e) { link = 100000000; }
        return r + empty + npe + link;
    }

    public static int threadOperations() throws InterruptedException {
        Thread t = new Thread("worker");
        t.setName("renamed");
        t.setPriority(Thread.MAX_PRIORITY);
        t.setDaemon(true);
        int prio = 0;
        try { t.setPriority(99); } catch (IllegalArgumentException e) { prio = 10; }
        int neg = 0;
        try { Thread.sleep(-1); } catch (IllegalArgumentException e) { neg = 100; }
        Thread.sleep(0);
        t.join();
        t.join(1);
        int npe = 0;
        try { t.setName(null); } catch (NullPointerException e) { npe = 1000; }
        return t.getName().length() + prio + neg + npe + (t.isAlive() ? 1 : 0) + t.getPriority() * 10000 + (t.isDaemon() ? 100000 : 0)
            + (Thread.interrupted() ? 1 : 0);
    }

    public static int classAccessors() {
        int r = Item.class.getSimpleName().length() + (Item.class.isInterface() ? 1 : 0) + Item.class.getModifiers() * 0
            + (Item.class.getSuperclass() == Object.class ? 10 : 0) + (Item.class.isArray() ? 1 : 0) + (int.class.isPrimitive() ? 100 : 0);
        r += (Item.class.getResource("NoSuchResource") == null ? 1000 : 0) + (Item.class.isAnnotationPresent(Deprecated.class) ? 1 : 0);
        int npe = 0;
        try { Item.class.getAnnotation(null); } catch (NullPointerException e) { npe = 10000; }
        return r + npe;
    }

    enum Suit { CLUBS, HEARTS }

    @SuppressWarnings({"unchecked", "rawtypes"})
    public static int enumCompare() {
        int r = Suit.CLUBS.compareTo(Suit.HEARTS) + (Suit.HEARTS.getDeclaringClass() == Suit.class ? 10 : 0) + (Suit.CLUBS.hashCode() != 0 ? 100 : 0);
        int cce = 0;
        try { ((Comparable) Suit.CLUBS).compareTo(Hue.RED); } catch (ClassCastException e) { cce = 1000; }
        int npe = 0;
        try { Suit.CLUBS.compareTo(null); } catch (NullPointerException e) { npe = 10000; }
        return r + cce + npe;
    }

    public static int objectsMethods() {
        Shown.shown = 0;
        Shown a = new Shown(1), b = new Shown(1);
        int r = (java.util.Objects.equals(a, b) ? 1 : 0) + (java.util.Objects.deepEquals(new Object[] { a }, new Object[] { b }) ? 10 : 0)
            + java.util.Objects.hashCode(a) * 100 + (java.util.Objects.hash(a, b) != 0 ? 1000 : 0) + java.util.Objects.toString(a).length() * 10000
            + java.util.Objects.toString(null, "d").length() + java.util.Objects.compare(new Item(1), new Item(2), new ByValue())
            + (java.util.Objects.isNull(a) ? 1 : 0) + (java.util.Objects.nonNull(a) ? 2 : 0);
        int bounds = 0;
        try { java.util.Objects.checkIndex(3, 2); } catch (IndexOutOfBoundsException e) { bounds = 100000; }
        return r + bounds + Shown.shown * 1000000;
    }

    public static int arraysMethods() {
        Shown.shown = 0;
        Shown[] shown = { new Shown(1), new Shown(2) };
        int r = java.util.Arrays.toString(shown).length() + java.util.Arrays.deepToString(new Object[] { shown }).length() * 10
            + (java.util.Arrays.hashCode(shown) != 0 ? 100 : 0) + (java.util.Arrays.equals(shown, new Shown[] { new Shown(1), new Shown(2) }) ? 1000 : 0)
            + java.util.Arrays.toString(new int[] { 1, 2 }).length() + (java.util.Arrays.equals(new int[] { 1 }, new int[] { 1 }) ? 1 : 0)
            + java.util.Arrays.hashCode(new long[] { 1L }) * 0;
        int[] ints = { 3, 1, 2 };
        java.util.Arrays.sort(ints);
        java.util.Arrays.sort(ints, 0, 2);
        Item.compareCalls = 0;
        Item[] items = { new Item(2), new Item(1), new Item(3) };
        java.util.Arrays.sort(items);
        java.util.Arrays.sort(items, 1, 3, new ByValue());
        java.util.Arrays.sort(items, 0, 2);
        int found = java.util.Arrays.binarySearch(new Item[] { new Item(1), new Item(2) }, new Item(2));
        int range = 0;
        try { java.util.Arrays.sort(ints, 2, 1); } catch (IllegalArgumentException e) { range = 10000; }
        int bounds = 0;
        try { java.util.Arrays.sort(items, 0, 5); } catch (ArrayIndexOutOfBoundsException e) { bounds = 100000; }
        return r + ints[0] * 1000000 + items[0].value() * 10000000 + found + range + bounds + (Item.compareCalls > 0 ? 3 : 0) + Shown.shown;
    }

    public static int randomDateTokenizer() {
        java.util.Random random = new java.util.Random(42);
        random.setSeed(7);
        int r = random.nextInt(10) + (random.nextInt(1, 2) == 1 ? 10 : 0) + (random.nextDouble() < 1.0 ? 100 : 0);
        byte[] bytes = new byte[2];
        random.nextBytes(bytes);
        int bound = 0;
        try { random.nextInt(0); } catch (IllegalArgumentException e) { bound = 1000; }
        java.util.Date d1 = new java.util.Date(1000), d2 = new java.util.Date(2000);
        r += (d1.before(d2) ? 10000 : 0) + d1.compareTo(d2) + (int) (d2.getTime() / 1000);
        java.util.StringTokenizer tokens = new java.util.StringTokenizer("a b,c", " ");
        r += tokens.countTokens() * 100000 + tokens.nextToken().length() + tokens.nextToken(",").length() * 10;
        tokens.nextToken();
        int none = 0;
        try { tokens.nextToken(); } catch (java.util.NoSuchElementException e) { none = 1000000; }
        int npe = 0;
        try { new java.util.StringTokenizer(null); } catch (NullPointerException e) { npe = 10000000; }
        return r + bound + none + npe + (tokens.hasMoreTokens() ? 1 : 0);
    }

    public static int ioConstructors() {
        java.io.File f = new java.io.File("dir", "name.txt");
        int r = f.getName().length() + (new java.io.File("x").isAbsolute() ? 1 : 0) + f.toPath().getNameCount() * 10;
        int npe = 0;
        try { new java.io.File((String) null); } catch (NullPointerException e) { npe = 100; }
        try { new java.io.InputStreamReader(null); } catch (NullPointerException e) { npe += 1000; }
        try { new java.io.BufferedReader(new java.io.StringReader("x"), 0); } catch (IllegalArgumentException e) { npe += 10000; }
        try { new java.io.StringWriter(-1); } catch (IllegalArgumentException e) { npe += 100000; }
        java.io.ByteArrayOutputStream bytes = new java.io.ByteArrayOutputStream();
        java.io.CharArrayWriter chars = new java.io.CharArrayWriter();
        return r + npe + bytes.size() + chars.toCharArray().length + new java.io.StringWriter().toString().length();
    }

    public static int printWriters() {
        Shown.shown = 0;
        java.io.StringWriter out = new java.io.StringWriter();
        java.io.PrintWriter pw = new java.io.PrintWriter(out);
        pw.print(new Shown(1));
        pw.println(new Shown(2));
        pw.print(3);
        pw.println("s");
        pw.print(new char[] { 'c' });
        pw.printf("%s", new Shown(4));
        pw.format(java.util.Locale.ROOT, "%s", new Shown(5));
        pw.flush();
        int npe = 0;
        try { pw.print((char[]) null); } catch (NullPointerException e) { npe = 1000; }
        return out.toString().length() + Shown.shown * 100 + npe + (pw.checkError() ? 1 : 0);
    }

    public static int executorRejection() {
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(1, 1, 0, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.LinkedBlockingQueue<>());
        pool.shutdown();
        int rejected = 0;
        try { pool.execute(() -> {}); } catch (java.util.concurrent.RejectedExecutionException e) { rejected = 1; }
        try { pool.submit(() -> 1); } catch (java.util.concurrent.RejectedExecutionException e) { rejected += 10; }
        int arg = 0;
        try { java.util.concurrent.Executors.newFixedThreadPool(0); } catch (IllegalArgumentException e) { arg = 100; }
        java.util.concurrent.ExecutorService cached = java.util.concurrent.Executors.newCachedThreadPool();
        cached.shutdownNow();
        return rejected + arg + (pool.isShutdown() ? 1000 : 0) + (cached.isShutdown() ? 10000 : 0);
    }

    // ExecutorService.submit and Future.get: a pool without core threads and with a SynchronousQueue (as
    // Executors.newCachedThreadPool) starts a worker for each task, which runs it and stops (the keep-alive time is 0)
    public static int executorFutures() throws Exception {
        java.util.concurrent.ThreadPoolExecutor pool = new java.util.concurrent.ThreadPoolExecutor(0, 4, 0, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<>());
        java.util.concurrent.Future<Eq> made = pool.submit(() -> new Eq(5));
        Eq given = new Eq(6);
        java.util.concurrent.Future<Eq> ran = pool.submit(() -> {}, given);
        java.util.concurrent.Future<?> plain = pool.submit(() -> {});
        java.util.concurrent.Future<Eq> failing = pool.submit((java.util.concurrent.Callable<Eq>) () -> { throw new IllegalStateException(); });
        int failed = 0;
        try { failing.get(); } catch (java.util.concurrent.ExecutionException e) { failed = e.getCause() instanceof IllegalStateException ? 1000 : 1; }
        int npe = 0;
        try { pool.submit((Runnable) null); } catch (NullPointerException e) { npe = 10000; }
        pool.shutdown();
        return made.get().value() + (ran.get(1, java.util.concurrent.TimeUnit.SECONDS) == given ? 10 : 0) + (plain.get() == null ? 100 : 0) + failed + npe;
    }

    // ScheduledExecutorService.schedule: a pool without core threads starts a worker for the task
    public static int scheduledFutures() throws Exception {
        java.util.concurrent.ScheduledThreadPoolExecutor pool = new java.util.concurrent.ScheduledThreadPoolExecutor(0);
        java.util.concurrent.ScheduledFuture<Eq> made = pool.schedule(() -> new Eq(5), 0, java.util.concurrent.TimeUnit.SECONDS);
        int npe = 0;
        try { pool.schedule(() -> {}, 0, null); } catch (NullPointerException e) { npe = 10; }
        int value = made.get().value();
        pool.shutdown();
        return value + npe;
    }

    // Enum.valueOf: the constant of the name (Hue.valueOf calls it), an IllegalArgumentException for another name or a
    // class that is no enum, a NullPointerException for a null name. The constants of TimeUnit, an enum of the library,
    // are unknown to the analysis.
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static int enumValueOf() {
        Hue h = Enum.valueOf(Hue.class, "GREEN");
        int iae = 0;
        try { Enum.valueOf(Hue.class, "PINK"); } catch (IllegalArgumentException e) { iae = 10; }
        int npe = 0;
        try { Enum.valueOf(Hue.class, null); } catch (NullPointerException e) { npe = 100; }
        int notEnum = 0;
        try { Enum.valueOf((Class) Plain.class, "RED"); } catch (IllegalArgumentException e) { notEnum = 1000; }
        return h.ordinal() + iae + npe + notEnum + (Hue.valueOf("BLUE") == Hue.BLUE ? 10000 : 0) +
            (Enum.valueOf(java.util.concurrent.TimeUnit.class, "SECONDS") == java.util.concurrent.TimeUnit.SECONDS ? 100000 : 0);
    }

    // the sized factories of Java 19 create empty collections and maps of the model, which keep their contents
    public static Object sizedFactories() {
        java.util.HashMap<Item, Item> m = java.util.HashMap.newHashMap(4);
        java.util.LinkedHashMap<Item, Item> lm = java.util.LinkedHashMap.newLinkedHashMap(4);
        java.util.WeakHashMap<Item, Item> wm = java.util.WeakHashMap.newWeakHashMap(4);
        java.util.HashSet<Item> s = java.util.HashSet.newHashSet(4);
        java.util.LinkedHashSet<Item> ls = java.util.LinkedHashSet.newLinkedHashSet(4);
        Item a = new Item(1);
        m.put(a, a);
        lm.putAll(m);
        wm.putAll(lm);
        s.addAll(wm.keySet());
        ls.addAll(s);
        return ls.iterator().next();
    }

    // Lookup.findClass finds the class of the name, so the handle of its constructor creates Items only
    public static Object lookupFindClassConstructor() throws Throwable {
        java.lang.invoke.MethodHandles.Lookup lookup = java.lang.invoke.MethodHandles.lookup();
        Class<?> c = lookup.findClass("sturdy.language.bytecode.programs.JDKModelTargets$Item");
        return lookup.findConstructor(c, java.lang.invoke.MethodType.methodType(void.class, int.class)).invoke(7);
    }

    // the result of a task: Future.get returns it, also for an executor that the analysis does not know (the result of
    // Executors.newCachedThreadPool)
    public static Object futureResult() throws Exception {
        return java.util.concurrent.Executors.newCachedThreadPool().submit(() -> new Eq(1)).get();
    }

    // Enum.valueOf of a name that is known returns the constant of the name
    public static Object enumConstantOfName() {
        return Enum.valueOf(Hue.class, "GREEN");
    }

    public static int objectMonitors() throws InterruptedException {
        Object lock = new Object();
        int r = 0;
        // the concrete interpreter does not check the owner of monitors or the timeout of wait, so the result does not
        // depend on these exceptions (the analysis covers both outcomes)
        try { lock.notify(); } catch (IllegalMonitorStateException e) { r += 0; }
        try { lock.notifyAll(); } catch (IllegalMonitorStateException e) { r += 0; }
        try { lock.wait(); } catch (IllegalMonitorStateException e) { r += 0; }
        synchronized (lock) {
            lock.notify();
            lock.notifyAll();
            try { lock.wait(-1); } catch (IllegalArgumentException e) { r += 0; }
        }
        return r + (lock.hashCode() != 0 ? 10000 : 0) + (lock.getClass() == Object.class ? 100000 : 0);
    }

    // the constructor of RenderingHints accepts a null map (no hints), unlike the constructors of the other maps
    public static int renderingHintsNullMap() {
        java.awt.RenderingHints none = new java.awt.RenderingHints(null);
        java.util.Map<java.awt.RenderingHints.Key, Object> init = new java.util.HashMap<>();
        init.put(java.awt.RenderingHints.KEY_ANTIALIASING, java.awt.RenderingHints.VALUE_ANTIALIAS_ON);
        java.awt.RenderingHints some = new java.awt.RenderingHints(init);
        int npe = 0;
        try { new java.util.HashMap<Object, Object>(null); } catch (NullPointerException e) { npe = 100; }
        return none.size() + 10 * some.size() + npe;
    }
}
