package com.orgask.authz.spicedb;

import com.authzed.api.v1.CheckPermissionRequest;
import com.authzed.api.v1.CheckPermissionResponse;
import com.authzed.api.v1.DiffSchemaRequest;
import com.authzed.api.v1.LookupResourcesRequest;
import com.authzed.api.v1.ObjectReference;
import com.authzed.api.v1.PermissionsServiceGrpc;
import com.authzed.api.v1.ReadRelationshipsRequest;
import com.authzed.api.v1.ReadSchemaRequest;
import com.authzed.api.v1.ReflectionSchemaDiff;
import com.authzed.api.v1.RelationshipFilter;
import com.authzed.api.v1.RelationshipUpdate;
import com.authzed.api.v1.SchemaServiceGrpc;
import com.authzed.api.v1.SubjectReference;
import com.authzed.api.v1.WriteRelationshipsRequest;
import com.authzed.api.v1.WriteSchemaRequest;
import com.authzed.grpcutil.BearerToken;
import com.google.protobuf.Timestamp;
import com.orgask.authz.Authorizer;
import com.orgask.authz.Consistency;
import com.orgask.authz.ObjectRef;
import com.orgask.authz.Relationship;
import com.orgask.authz.RelationshipStore;
import com.orgask.authz.SchemaManager;
import com.orgask.authz.SubjectRef;
import com.orgask.authz.ZedToken;
import io.grpc.ManagedChannel;
import io.grpc.ManagedChannelBuilder;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;

/** SpiceDB over gRPC. Thread-safe; create one per application and close it on shutdown. */
public final class SpiceDbClient implements Authorizer, RelationshipStore, SchemaManager, AutoCloseable {

    /** What the setup check says about SpiceDB (ADR-0038). */
    public enum State { READY, UNREACHABLE, KEY_REFUSED, OTHER_SCHEMA }

    private final ManagedChannel channel;
    private final PermissionsServiceGrpc.PermissionsServiceBlockingStub permissions;
    private final SchemaServiceGrpc.SchemaServiceBlockingStub schemas;
    private final Duration timeout;

    private SpiceDbClient(ManagedChannel channel, String presharedKey, Duration timeout) {
        this.channel = channel;
        BearerToken credentials = new BearerToken(presharedKey);
        this.permissions = PermissionsServiceGrpc.newBlockingStub(channel).withCallCredentials(credentials);
        this.schemas = SchemaServiceGrpc.newBlockingStub(channel).withCallCredentials(credentials);
        this.timeout = timeout;
    }

    /**
     * @param target    host:port of the SpiceDB gRPC API
     * @param plaintext use an unencrypted connection (local development and tests only)
     */
    public static SpiceDbClient connect(String target, String presharedKey, boolean plaintext, Duration timeout) {
        ManagedChannelBuilder<?> builder = ManagedChannelBuilder.forTarget(target);
        if (plaintext) {
            builder.usePlaintext();
        } else {
            builder.useTransportSecurity();
        }
        return new SpiceDbClient(builder.build(), presharedKey, timeout);
    }

    // ---- Authorizer ----------------------------------------------------------------------------

    @Override
    public boolean check(ObjectRef resource, String permission, SubjectRef subject, Consistency consistency) {
        CheckPermissionResponse response = permissions().checkPermission(CheckPermissionRequest.newBuilder()
                .setConsistency(toProto(consistency))
                .setResource(toProto(resource))
                .setPermission(permission)
                .setSubject(toProto(subject))
                .build());
        return switch (response.getPermissionship()) {
            case PERMISSIONSHIP_HAS_PERMISSION -> true;
            case PERMISSIONSHIP_CONDITIONAL_PERMISSION ->
                    throw new IllegalStateException("conditional permission: caveat context required for " + resource);
            default -> false;
        };
    }

    @Override
    public List<String> lookupResources(String resourceType, String permission, SubjectRef subject,
                                        Consistency consistency) {
        List<String> ids = new ArrayList<>();
        permissions().lookupResources(LookupResourcesRequest.newBuilder()
                        .setConsistency(toProto(consistency))
                        .setResourceObjectType(resourceType)
                        .setPermission(permission)
                        .setSubject(toProto(subject))
                        .build())
                .forEachRemaining(response -> ids.add(response.getResourceObjectId()));
        return ids;
    }

    // ---- RelationshipStore ---------------------------------------------------------------------

    @Override
    public List<Relationship> read(ObjectRef resource) {
        List<Relationship> result = new ArrayList<>();
        permissions().readRelationships(ReadRelationshipsRequest.newBuilder()
                        .setConsistency(toProto(Consistency.fullyConsistent()))
                        .setRelationshipFilter(RelationshipFilter.newBuilder()
                                .setResourceType(resource.type())
                                .setOptionalResourceId(resource.id()))
                        .build())
                .forEachRemaining(response -> result.add(fromProto(response.getRelationship())));
        return result;
    }

    @Override
    public Optional<ZedToken> write(Collection<Relationship> touch, Collection<Relationship> delete) {
        if (touch.isEmpty() && delete.isEmpty()) {
            return Optional.empty();
        }
        WriteRelationshipsRequest.Builder request = WriteRelationshipsRequest.newBuilder();
        touch.forEach(r -> request.addUpdates(update(RelationshipUpdate.Operation.OPERATION_TOUCH, r)));
        delete.forEach(r -> request.addUpdates(update(RelationshipUpdate.Operation.OPERATION_DELETE, r.key())));
        String token = permissions().writeRelationships(request.build()).getWrittenAt().getToken();
        return Optional.of(new ZedToken(token));
    }

    /** @param schemaText the one that this version needs; writing it is left to {@link #ensureSchema} */
    public State state(String schemaText) {
        try {
            // SpiceDB sorts what it stores, so the texts always differ. Comments don't count either.
            return schemas().diffSchema(DiffSchemaRequest.newBuilder().setConsistency(toProto(Consistency.fullyConsistent())).setComparisonSchema(schemaText).build())
                    .getDiffsList().stream().allMatch(SpiceDbClient::onlyAComment) ? State.READY : State.OTHER_SCHEMA;
        } catch (StatusRuntimeException e) {
            return switch (e.getStatus().getCode()) {
                case NOT_FOUND -> State.OTHER_SCHEMA;   // none yet
                case UNAUTHENTICATED, PERMISSION_DENIED -> State.KEY_REFUSED;
                default -> State.UNREACHABLE;
            };
        }
    }

    private static boolean onlyAComment(ReflectionSchemaDiff diff) {
        return switch (diff.getDiffCase()) {
            case DEFINITION_DOC_COMMENT_CHANGED, RELATION_DOC_COMMENT_CHANGED, PERMISSION_DOC_COMMENT_CHANGED, CAVEAT_DOC_COMMENT_CHANGED -> true;
            default -> false;
        };
    }

    // ---- SchemaManager -------------------------------------------------------------------------

    @Override
    public String readSchema() {
        try {
            return schemas().readSchema(ReadSchemaRequest.getDefaultInstance()).getSchemaText();
        } catch (StatusRuntimeException e) {
            if (e.getStatus().getCode() == Status.Code.NOT_FOUND) {
                return "";
            }
            throw e;
        }
    }

    @Override
    public boolean ensureSchema(String schemaText) {
        if (readSchema().strip().equals(schemaText.strip())) {
            return false;
        }
        schemas().writeSchema(WriteSchemaRequest.newBuilder().setSchema(schemaText).build());
        return true;
    }

    @Override
    public void close() {
        channel.shutdown();
        try {
            if (!channel.awaitTermination(5, TimeUnit.SECONDS)) {
                channel.shutdownNow();
            }
        } catch (InterruptedException e) {
            channel.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    // ---- mapping -------------------------------------------------------------------------------

    private PermissionsServiceGrpc.PermissionsServiceBlockingStub permissions() {
        return permissions.withDeadlineAfter(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private SchemaServiceGrpc.SchemaServiceBlockingStub schemas() {
        return schemas.withDeadlineAfter(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private static RelationshipUpdate update(RelationshipUpdate.Operation operation, Relationship relationship) {
        return RelationshipUpdate.newBuilder().setOperation(operation).setRelationship(toProto(relationship)).build();
    }

    private static com.authzed.api.v1.Consistency toProto(Consistency consistency) {
        com.authzed.api.v1.Consistency.Builder builder = com.authzed.api.v1.Consistency.newBuilder();
        return switch (consistency) {
            case Consistency.MinimizeLatency m -> builder.setMinimizeLatency(true).build();
            case Consistency.AtLeastAsFresh(ZedToken token) -> builder
                    .setAtLeastAsFresh(com.authzed.api.v1.ZedToken.newBuilder().setToken(token.value()))
                    .build();
            case Consistency.FullyConsistent f -> builder.setFullyConsistent(true).build();
        };
    }

    private static ObjectReference toProto(ObjectRef object) {
        return ObjectReference.newBuilder().setObjectType(object.type()).setObjectId(object.id()).build();
    }

    private static SubjectReference toProto(SubjectRef subject) {
        SubjectReference.Builder builder = SubjectReference.newBuilder().setObject(toProto(subject.object()));
        if (subject.relation() != null) {
            builder.setOptionalRelation(subject.relation());
        }
        return builder.build();
    }

    private static com.authzed.api.v1.Relationship toProto(Relationship relationship) {
        com.authzed.api.v1.Relationship.Builder builder = com.authzed.api.v1.Relationship.newBuilder()
                .setResource(toProto(relationship.resource()))
                .setRelation(relationship.relation())
                .setSubject(toProto(relationship.subject()));
        if (relationship.expiresAt() != null) {
            Instant expiresAt = relationship.expiresAt();
            builder.setOptionalExpiresAt(Timestamp.newBuilder()
                    .setSeconds(expiresAt.getEpochSecond())
                    .setNanos(expiresAt.getNano()));
        }
        return builder.build();
    }

    private static Relationship fromProto(com.authzed.api.v1.Relationship relationship) {
        ObjectReference subject = relationship.getSubject().getObject();
        String subjectRelation = relationship.getSubject().getOptionalRelation();
        Instant expiresAt = relationship.hasOptionalExpiresAt()
                ? Instant.ofEpochSecond(relationship.getOptionalExpiresAt().getSeconds(),
                        relationship.getOptionalExpiresAt().getNanos())
                : null;
        return new Relationship(
                new ObjectRef(relationship.getResource().getObjectType(), relationship.getResource().getObjectId()),
                relationship.getRelation(),
                new SubjectRef(new ObjectRef(subject.getObjectType(), subject.getObjectId()),
                        subjectRelation.isEmpty() ? null : subjectRelation),
                expiresAt);
    }
}
