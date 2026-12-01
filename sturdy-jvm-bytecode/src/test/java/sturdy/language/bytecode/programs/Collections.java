package sturdy.language.bytecode.programs;

import java.util.*;

public class Collections {
    public static void main(String[] args) {
        List<Integer> list = new ArrayList<>();
        for (int i = 0; i < 20; i++) list.add(i * i % 17);
        System.out.println(list);
        int sum = 0;
        for (int x : list) sum += x;
        System.out.println(sum);
        java.util.Collections.sort(list);
        System.out.println(list);
        list.sort((x, y) -> y - x);
        System.out.println(list.get(0) + " " + list.size());
        Map<String, Integer> counts = new HashMap<>();
        String[] words = {"a", "b", "a", "c", "b", "a"};
        for (String w : words) counts.merge(w, 1, Integer::sum);
        System.out.println(counts.get("a") + " " + counts.get("b") + " " + counts.get("c") + " " + counts.get("d"));
        TreeMap<String, Integer> sortedCounts = new TreeMap<>(counts);
        System.out.println(sortedCounts);
        Set<Integer> set = new HashSet<>(list);
        System.out.println(set.size() + " " + set.contains(16) + " " + set.contains(3));
        Deque<String> stack = new ArrayDeque<>();
        stack.push("x"); stack.push("y");
        System.out.println(stack.pop() + stack.peek());
        LinkedList<Integer> ll = new LinkedList<>(List.of(3, 1, 2));
        ll.addFirst(0);
        ll.removeLast();
        System.out.println(ll);
        Integer boxed = 1000;
        Integer other = 1000;
        System.out.println(boxed.equals(other));
        Integer small = 100, small2 = 100;
        System.out.println(small == small2);
        Iterator<Integer> it = ll.iterator();
        while (it.hasNext()) if (it.next() == 1) it.remove();
        System.out.println(ll);
        PriorityQueue<Integer> pq = new PriorityQueue<>(Arrays.asList(5, 2, 8, 1));
        StringBuilder sb = new StringBuilder();
        while (!pq.isEmpty()) sb.append(pq.poll()).append(' ');
        System.out.println(sb.toString().trim());
    }
}
