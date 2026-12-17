package com.example.nosqllab2.graph.sync;

import com.example.nosqllab2.storage.StorageKey;
import com.example.nosqllab2.users.UserRepository.AccessUser;
import com.example.nosqllab2.users.UserRoles;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public record GraphProjection(List<Vertex> vertices, List<Edge> edges) {
    public static final String OWNER = "access-control-v1";

    static GraphProjection from(AccessPolicy policy, List<AccessUser> users) {
        Map<String, Vertex> vertices = new LinkedHashMap<>();
        List<Edge> edges = new ArrayList<>();
        Map<String, AccessPolicy.Role> roles = new LinkedHashMap<>();

        for (AccessPolicy.Role role : policy.roles()) {
            add(vertices, "Role", role.id(), Map.of("displayName", role.displayName(), "origin", "access-policy"));
            roles.put(role.id(), role);
        }
        if (!roles.keySet().containsAll(Set.of("AUTHENTICATED", "TEACHER", "ADMIN"))) {
            throw new IllegalArgumentException("The access policy is missing a role used by the application");
        }
        for (AccessPolicy.Permission permission : policy.permissions()) {
            add(vertices, "Permission", permission.id(), Map.of("action", permission.action(), "origin", "access-policy"));
            edges.add(edge("APPLIES_TO", id("Permission", permission.id()), id("Resource", permission.resource()), "access-policy"));
        }
        for (AccessPolicy.Resource resource : policy.resources()) {
            add(vertices, "Resource", resource.id(), Map.of("path", resource.path(), "origin", "access-policy"));
        }
        Set<String> checked = new HashSet<>();
        for (AccessPolicy.Role role : roles.values()) {
            checkInheritance(role.id(), roles, new HashSet<>(), checked);
            for (String parent : role.inherits()) {
                edges.add(edge("INHERITS", id("Role", role.id()), id("Role", parent), "access-policy"));
            }
            for (String permission : role.grants()) {
                edges.add(edge("GRANTS", id("Role", role.id()), id("Permission", permission), "access-policy"));
            }
        }
        for (AccessUser user : users) {
            String name = user.name() == null ? "" : user.name();
            add(vertices, "User", user.id(), Map.of("displayName", name, "sourceId", user.id(), "origin", "firestore:users"));
            String role = UserRoles.ADMIN.equals(user.role()) ? "ADMIN"
                    : UserRoles.TEACHER.equals(user.role()) ? "TEACHER" : "AUTHENTICATED";
            edges.add(edge("HAS_ROLE", id("User", user.id()), id("Role", role), "firestore:users"));
        }

        Set<String> edgeIds = new HashSet<>();
        for (Edge edge : edges) {
            if (!vertices.containsKey(edge.from()) || !vertices.containsKey(edge.to())) {
                throw new IllegalArgumentException("Unresolved access policy edge: " + edge.label());
            }
            if (!edgeIds.add(edge.externalId())) {
                throw new IllegalArgumentException("Duplicate access policy edge: " + edge.label());
            }
        }
        return new GraphProjection(List.copyOf(vertices.values()), List.copyOf(edges));
    }

    private static void checkInheritance(String roleId, Map<String, AccessPolicy.Role> roles,
                                         Set<String> path, Set<String> checked) {
        if (checked.contains(roleId)) return;
        AccessPolicy.Role role = roles.get(roleId);
        if (role == null || !path.add(roleId)) {
            throw new IllegalArgumentException("Missing role or inheritance cycle: " + roleId);
        }
        for (String parent : role.inherits()) {
            checkInheritance(parent, roles, path, checked);
        }
        path.remove(roleId);
        checked.add(roleId);
    }

    private static void add(Map<String, Vertex> vertices, String label, String key, Map<String, String> properties) {
        String externalId = id(label, key);
        if (vertices.putIfAbsent(externalId, new Vertex(externalId, label, properties)) != null) {
            throw new IllegalArgumentException("Duplicate projection vertex: " + externalId);
        }
    }

    private static String id(String label, String key) {
        if (key == null || key.isBlank()) throw new IllegalArgumentException("Empty ID for " + label);
        return label + ":" + key;
    }

    private static Edge edge(String label, String from, String to, String origin) {
        String key = label + ":" + from.length() + ":" + from + to;
        return new Edge(label + ":" + StorageKey.hash(key), label, from, to, Map.of("origin", origin));
    }

    interface Entry {
        String externalId();
        String label();
        Map<String, String> properties();
    }

    record Vertex(String externalId, String label, Map<String, String> properties) implements Entry {}
    record Edge(String externalId, String label, String from, String to, Map<String, String> properties) implements Entry {}
}
