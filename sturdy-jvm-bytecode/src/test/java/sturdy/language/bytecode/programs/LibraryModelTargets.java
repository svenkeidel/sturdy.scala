package sturdy.language.bytecode.programs;

import java.util.*;

// Targets of LibraryModelsTest: every public static method without parameters tests the model of one library method
// (analyses.LibraryModels). The methods store objects of the program (Item) in a library data structure, get them back
// and call a method of the program on them, whose result they return.
public class LibraryModelTargets {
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
        String[] names = { "sturdy.language.bytecode.programs.LibraryModelTargets$ForNameA",
                           "sturdy.language.bytecode.programs.LibraryModelTargets$ForNameB" };
        int sum = 0;
        for (String n : names)
            sum = sum * 10 + ((ForNameBase) Class.forName(n).getDeclaredConstructor().newInstance()).value();
        return sum;
    }

    // the system property of the factory takes precedence over the providers in META-INF/services
    public static final class PropertyDatatypeFactory extends TestDatatypeFactory {
        static Item last;
        public PropertyDatatypeFactory() { }
        @Override public javax.xml.datatype.Duration newDuration(String s) { last = new Item(s.length() + 100); return null; }
    }

    public static int jaxpFactoryFromSystemProperty() throws Exception {
        String key = "javax.xml.datatype.DatatypeFactory";
        System.setProperty(key, "sturdy.language.bytecode.programs.LibraryModelTargets$PropertyDatatypeFactory");
        try {
            javax.xml.datatype.DatatypeFactory f = javax.xml.datatype.DatatypeFactory.newInstance();
            f.newDuration("P2D");
            return PropertyDatatypeFactory.last.value() * 10 + (f instanceof PropertyDatatypeFactory ? 1 : 0);
        } finally {
            System.clearProperty(key);
        }
    }
}
