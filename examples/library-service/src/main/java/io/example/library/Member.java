package io.example.library;

/** A library member who can borrow and reserve books. */
public class Member {
    private final String id;
    private final String name;
    private final String email;

    public Member(String id, String name, String email) {
        this.id = id;
        this.name = name;
        this.email = email;
    }

    public String getId() { return id; }
    public String getName() { return name; }
    public String getEmail() { return email; }
}
