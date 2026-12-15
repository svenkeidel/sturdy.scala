package sturdy.language.bytecode.programs;

import java.util.*;

// Targets of ModelCorrectnessTest: each public static method without parameters builds the arguments of one call of a
// modeled JDK method and ends with that call, the probe: the last invoke instruction of the method. The test compares
// the effects of the probe in the analysis with the models (analyses.AbstractJDKModels) with its effects in a deep
// analysis that analyzes the bytecode of the JDK method (and of the JDK methods it calls) instead.
//
// The objects of the program (Item, Key) are what the comparison follows: the models must return, store and call back
// the objects of the program that the JDK's bytecode returns, stores and calls back.
public class ModelCorrectnessTargets {
    public static final class Item implements Comparable<Item> {
        final int value;
        public Item(int value) { this.value = value; }
        @Override public int hashCode() { return value; }
        @Override public boolean equals(Object o) { return o instanceof Item && ((Item) o).value == value; }
        @Override public int compareTo(Item o) { return Integer.compare(value, o.value); }
        @Override public String toString() { return "Item"; }
    }

    public static final class Key {
        final int value;
        public Key(int value) { this.value = value; }
        @Override public int hashCode() { return value; }
        @Override public boolean equals(Object o) { return o instanceof Key && ((Key) o).value == value; }
    }

    public static final class ByValue implements Comparator<Item> {
        @Override public int compare(Item a, Item b) { return Integer.compare(a.value, b.value); }
    }

    // functions of the program (classes, not lambdas, so that the deep analysis does not need the lambda metafactory)
    public static final class MakeItem implements java.util.function.Function<Key, Item> {
        @Override public Item apply(Key k) { return new Item(k.value); }
    }

    public static final class Remember implements java.util.function.Consumer<Item> {
        Item last;
        @Override public void accept(Item i) { last = i; }
    }

    public static final class IsOne implements java.util.function.Predicate<Item> {
        @Override public boolean test(Item i) { return i.value == 1; }
    }

    public static final class MakeTask implements java.util.concurrent.Callable<Item> {
        @Override public Item call() { return new Item(1); }
    }

    public static final class Fail implements java.util.concurrent.Callable<Item> {
        @Override public Item call() { throw new IllegalStateException(); }
    }

    public static final class Mark implements Runnable {
        Item seen;
        @Override public void run() { seen = new Item(1); }
    }

    public enum Level { LOW, HIGH }

    // -------------------------------------------------------------------------------------------------------------
    // ArrayList

    public static boolean arrayListAdd() {
        ArrayList<Item> list = new ArrayList<>();
        return list.add(new Item(1));
    }

    public static Item arrayListGet() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.get(0);
    }

    public static Item arrayListSet() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.set(0, new Item(2));
    }

    public static Item arrayListRemoveIndex() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.remove(0);
    }

    public static boolean arrayListContains() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.contains(new Item(2));
    }

    public static int arrayListIndexOf() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.indexOf(new Item(2));
    }

    public static Object[] arrayListToArray() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.toArray();
    }

    public static ArrayList<Item> arrayListCopy() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return new ArrayList<>(list);
    }

    public static boolean arrayListAddAll() {
        ArrayList<Item> list = new ArrayList<>();
        ArrayList<Item> other = new ArrayList<>();
        other.add(new Item(1));
        return list.addAll(other);
    }

    public static Iterator<Item> arrayListIterator() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.iterator();
    }

    public static Item iteratorNext() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        Iterator<Item> it = list.iterator();
        return it.next();
    }

    public static void arrayListClear() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.clear();
    }

    public static void arrayListSort() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(2));
        list.add(new Item(1));
        list.sort(new ByValue());
    }

    // -------------------------------------------------------------------------------------------------------------
    // LinkedList, ArrayDeque

    public static void linkedListAddFirst() {
        LinkedList<Item> list = new LinkedList<>();
        list.addFirst(new Item(1));
    }

    public static Item linkedListPoll() {
        LinkedList<Item> list = new LinkedList<>();
        list.add(new Item(1));
        return list.poll();
    }

    public static Item linkedListGetFirst() {
        LinkedList<Item> list = new LinkedList<>();
        return list.getFirst();
    }

    public static void arrayDequePush() {
        ArrayDeque<Item> deque = new ArrayDeque<>();
        deque.push(new Item(1));
    }

    public static Item arrayDequePop() {
        ArrayDeque<Item> deque = new ArrayDeque<>();
        deque.push(new Item(1));
        return deque.pop();
    }

    public static Item arrayDequePeek() {
        ArrayDeque<Item> deque = new ArrayDeque<>();
        deque.add(new Item(1));
        return deque.peekLast();
    }

    // -------------------------------------------------------------------------------------------------------------
    // HashMap, HashSet, TreeMap, TreeSet

    public static Item hashMapPut() {
        HashMap<Key, Item> map = new HashMap<>();
        return map.put(new Key(1), new Item(1));
    }

    public static Item hashMapGet() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        return map.get(new Key(2));
    }

    public static Item hashMapRemove() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        return map.remove(new Key(1));
    }

    public static boolean hashMapContainsKey() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        return map.containsKey(new Key(2));
    }

    public static Item hashMapGetOrDefault() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        return map.getOrDefault(new Key(2), new Item(2));
    }

    public static Item hashMapPutIfAbsent() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        return map.putIfAbsent(new Key(2), new Item(2));
    }

    public static Set<Key> hashMapKeySet() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        return map.keySet();
    }

    public static Collection<Item> hashMapValues() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        return map.values();
    }

    public static void hashMapPutAll() {
        HashMap<Key, Item> map = new HashMap<>();
        HashMap<Key, Item> other = new HashMap<>();
        other.put(new Key(1), new Item(1));
        map.putAll(other);
    }

    public static boolean hashSetAdd() {
        HashSet<Key> set = new HashSet<>();
        return set.add(new Key(1));
    }

    public static boolean hashSetContains() {
        HashSet<Key> set = new HashSet<>();
        set.add(new Key(1));
        return set.contains(new Key(2));
    }

    public static Item treeMapPut() {
        TreeMap<Item, Item> map = new TreeMap<>();
        map.put(new Item(1), new Item(10));
        return map.put(new Item(2), new Item(20));
    }

    public static Item treeMapGet() {
        TreeMap<Item, Item> map = new TreeMap<>(new ByValue());
        map.put(new Item(1), new Item(10));
        return map.get(new Item(2));
    }

    public static Item treeMapFirstKey() {
        TreeMap<Item, Item> map = new TreeMap<>();
        map.put(new Item(1), new Item(10));
        return map.firstKey();
    }

    public static boolean treeSetAdd() {
        TreeSet<Item> set = new TreeSet<>();
        set.add(new Item(1));
        return set.add(new Item(2));
    }

    public static Item hashMapComputeIfAbsent() {
        HashMap<Key, Item> map = new HashMap<>();
        return map.computeIfAbsent(new Key(1), new MakeItem());
    }

    public static Map.Entry<Key, Item> hashMapEntryNext() {
        HashMap<Key, Item> map = new HashMap<>();
        map.put(new Key(1), new Item(1));
        Iterator<Map.Entry<Key, Item>> it = map.entrySet().iterator();
        return it.next();
    }

    public static Item linkedHashMapPut() {
        LinkedHashMap<Key, Item> map = new LinkedHashMap<>();
        map.put(new Key(1), new Item(1));
        return map.put(new Key(1), new Item(2));
    }

    // -------------------------------------------------------------------------------------------------------------
    // callbacks of functions of the program, other collections

    public static void arrayListForEach() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        list.forEach(new Remember());
    }

    public static boolean arrayListRemoveIf() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return list.removeIf(new IsOne());
    }

    public static boolean priorityQueueAdd() {
        PriorityQueue<Item> queue = new PriorityQueue<>();
        queue.add(new Item(2));
        return queue.add(new Item(1));
    }

    public static Item priorityQueuePoll() {
        PriorityQueue<Item> queue = new PriorityQueue<>();
        queue.add(new Item(1));
        return queue.poll();
    }

    public static Item vectorGet() {
        Vector<Item> vector = new Vector<>();
        vector.addElement(new Item(1));
        return vector.elementAt(0);
    }

    public static Item stackPop() {
        Stack<Item> stack = new Stack<>();
        stack.push(new Item(1));
        return stack.pop();
    }

    // -------------------------------------------------------------------------------------------------------------
    // Collections, Arrays, Objects

    public static void collectionsSort() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(2));
        list.add(new Item(1));
        java.util.Collections.sort(list);
    }

    public static List<Item> listOf() {
        return List.of(new Item(1), new Item(2));
    }

    public static Item listOfGet() {
        List<Item> list = List.of(new Item(1), new Item(2));
        return list.get(1);
    }

    public static Map<Key, Item> mapOf() {
        return Map.of(new Key(1), new Item(1));
    }

    public static List<Item> unmodifiableList() {
        ArrayList<Item> list = new ArrayList<>();
        list.add(new Item(1));
        return java.util.Collections.unmodifiableList(list);
    }

    public static List<Item> singletonList() {
        return java.util.Collections.singletonList(new Item(1));
    }

    public static List<Item> arraysAsList() {
        Item[] items = new Item[] { new Item(1) };
        return Arrays.asList(items);
    }

    public static Item[] arraysCopyOf() {
        Item[] items = new Item[] { new Item(1) };
        return Arrays.copyOf(items, 2);
    }

    public static void arraysFill() {
        Item[] items = new Item[2];
        Arrays.fill(items, new Item(1));
    }

    public static Item requireNonNull() {
        Item item = new Item(1);
        return Objects.requireNonNull(item);
    }

    public static Item requireNonNullOfNull() {
        Item item = null;
        return Objects.requireNonNull(item);
    }

    public static Optional<Item> optionalOf() {
        return Optional.of(new Item(1));
    }

    public static Item optionalGet() {
        Optional<Item> o = Optional.of(new Item(1));
        return o.get();
    }

    public static Item optionalOrElse() {
        Optional<Item> o = Optional.empty();
        return o.orElse(new Item(2));
    }

    // -------------------------------------------------------------------------------------------------------------
    // strings

    public static String stringValueOf() {
        return String.valueOf(new Item(1));
    }

    public static StringBuilder stringBuilderAppend() {
        StringBuilder sb = new StringBuilder();
        return sb.append(new Item(1));
    }

    // -------------------------------------------------------------------------------------------------------------
    // executors and futures: a pool without core threads and with a SynchronousQueue (as Executors.newCachedThreadPool)
    // starts a worker for each task

    private static java.util.concurrent.ThreadPoolExecutor pool() {
        return new java.util.concurrent.ThreadPoolExecutor(0, 4, 0, java.util.concurrent.TimeUnit.SECONDS,
            new java.util.concurrent.SynchronousQueue<>());
    }

    public static java.util.concurrent.Future<Item> executorSubmit() {
        return pool().submit(new MakeTask());
    }

    public static java.util.concurrent.Future<Item> executorSubmitRunnable() {
        return pool().submit(new Mark(), new Item(2));
    }

    public static Item futureGet() throws Exception {
        java.util.concurrent.Future<Item> f = pool().submit(new MakeTask());
        return f.get();
    }

    public static Item futureGetTimeout() throws Exception {
        java.util.concurrent.Future<Item> f = pool().submit(new MakeTask());
        return f.get(1, java.util.concurrent.TimeUnit.SECONDS);
    }

    public static Item futureGetFailing() throws Exception {
        java.util.concurrent.Future<Item> f = pool().submit(new Fail());
        return f.get();
    }

    // -------------------------------------------------------------------------------------------------------------
    // enums

    public static Level enumValueOf() {
        return Enum.valueOf(Level.class, "HIGH");
    }

    public static Level enumValueOfMissing() {
        return Enum.valueOf(Level.class, "MIDDLE");
    }
}
