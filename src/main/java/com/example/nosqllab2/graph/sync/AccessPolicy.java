package com.example.nosqllab2.graph.sync;

import java.util.List;

record AccessPolicy(List<Role> roles, List<Permission> permissions, List<Resource> resources) {
    record Role(String id, String displayName, List<String> inherits, List<String> grants) {}
    record Permission(String id, String action, String resource) {}
    record Resource(String id, String path) {}
}
