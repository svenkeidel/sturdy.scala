package sturdy.language.bytecode.programs;

import java.util.*;
import java.util.stream.*;

public class Streams {
    record Person(String name, int age, String city) {}

    public static void main(String[] args) {
        List<Integer> nums = IntStream.rangeClosed(1, 10).boxed().collect(Collectors.toList());
        System.out.println(nums);
        System.out.println(nums.stream().filter(n -> n % 2 == 0).map(n -> n * n).collect(Collectors.toList()));
        System.out.println(nums.stream().mapToInt(Integer::intValue).sum());
        System.out.println(nums.stream().reduce(0, Integer::sum));
        System.out.println(IntStream.of(3, 1, 4, 1, 5, 9, 2, 6).max().getAsInt());
        System.out.println(Stream.of("b", "a", "c").sorted().collect(Collectors.joining(",", "[", "]")));
        List<Person> people = List.of(
            new Person("Ann", 34, "Mainz"), new Person("Bob", 25, "Berlin"),
            new Person("Cid", 41, "Mainz"), new Person("Dan", 19, "Berlin"), new Person("Eve", 29, "Hamburg"));
        Map<String, Long> byCity = people.stream().collect(Collectors.groupingBy(Person::city, TreeMap::new, Collectors.counting()));
        System.out.println(byCity);
        System.out.println(people.stream().filter(p -> p.age() > 26).map(Person::name).collect(Collectors.toList()));
        System.out.println(people.stream().mapToInt(Person::age).average().getAsDouble());
        Optional<Person> oldest = people.stream().max(Comparator.comparingInt(Person::age));
        System.out.println(oldest.map(Person::name).orElse("none"));
        System.out.println(people.stream().anyMatch(p -> p.city().equals("Hamburg")) + " " + people.stream().allMatch(p -> p.age() > 20));
        System.out.println(Arrays.stream(new int[]{5, 6, 7}).map(x -> x * 2).boxed().map(String::valueOf).collect(Collectors.joining("+")));
        System.out.println(Stream.iterate(1, x -> x * 3).limit(6).collect(Collectors.toList()));
        System.out.println(people.stream().sorted(Comparator.comparing(Person::city).thenComparing(Person::name, Comparator.reverseOrder()))
            .map(Person::name).collect(Collectors.joining(" ")));
    }
}
