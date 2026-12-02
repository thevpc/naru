package net.thevpc.naru.api.agent;

import net.thevpc.nuts.Nuts;
import net.thevpc.nuts.artifact.NId;
import net.thevpc.nuts.ext.NExtensions;
import net.thevpc.nuts.io.NPath;
import net.thevpc.nuts.spi.NComponent;
import net.thevpc.nuts.util.NOptional;

import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Assembles a {@link NaruWorkspace} from an optional set of <b>profiles</b> and
 * <b>extensions</b>.
 *
 * <p>naru's own distribution carries no extension: the app depends only on {@code naru-impl},
 * so what a given run can do is decided by what it loads. Two knobs express that:
 *
 * <ul>
 *   <li>A <b>profile</b> is a Maven artifact whose transitive dependencies are naru
 *       extensions. Naming one bundle is a single decision ("run this as the dev harness",
 *       "run this as a plain coding agent") instead of a list of artifacts.</li>
 *   <li>An <b>extension</b> is a single naru feature, loaded on its own.</li>
 * </ul>
 *
 * <p>Nothing is resolved or loaded until {@link #build()}. When neither a profile nor an
 * extension is declared, the builder falls back to the {@code dev} profile, whichever of
 * its installed coordinates resolves first.
 *
 * <p>A builder resolves artifacts through nuts: {@link #of()} reuses the running workspace
 * (a naru app's, say) and opens an in-memory one when there is none. To create a workspace
 * from the classes already on the classpath with no resolution at all, use
 * {@link NaruWorkspace#of()}.
 *
 * <pre>{@code
 * NaruWorkspace ws = NaruWorkspaceBuilder.of()
 *         .importExtension("net.thevpc.naru.modules:naru-profile-dev")
 *         .importExtension("net.thevpc.naru.modules:naru-budget-impl")
 *         .projectDirectory(NPath.of("./my-app"))
 *         .build();
 * }</pre>
 */
public interface NaruWorkspaceBuilder extends NComponent {
    static NaruWorkspaceBuilder of() {
        Nuts.require();
        NOptional<NaruWorkspaceBuilder> bySpi = NExtensions.get()
                .flatMap(x -> x.createComponent(NaruWorkspaceBuilder.class));
        if (bySpi.isPresent()) {
            return bySpi.get();
        }
        // A nuts-packaged app runs its own dependencies in an embedded classloader that
        // is not part of the workspace-wide extension registry, so the SPI lookup above
        // finds nothing and `/assess` never even starts. The implementation is always
        // next to this API at runtime; reflect over it exactly like NaruWorkspace.of().
        try {
            Class<?> impl = Class.forName("net.thevpc.naru.impl.engine.NaruWorkspaceBuilderImpl");
            return (NaruWorkspaceBuilder) impl.getConstructor().newInstance();
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(
                    "no naru workspace builder implementation found on the classpath (naru-impl is missing?)", e);
        }
    }

    /**
     * Declares one extension to load, in addition to any profile (or instead of one).
     * An explicitly named extension is loaded whether or not a declared profile also
     * bundles it.
     */
    NaruWorkspaceBuilder importExtension(NId extension);

    /**
     * Same as {@link #importExtension(NId)}, accepting a Maven coordinate such as
     * {@code group:artifact} or {@code group:artifact#version}.
     */
    default NaruWorkspaceBuilder importExtension(String nameOrId) {
        return importExtension(NId.of(nameOrId));
    }

    <T> NaruWorkspaceBuilder configure(Class<T> api, Supplier<T> supplier);

    <T> NaruWorkspaceBuilder configureSession(Class<T> api, Function<NaruSession, T> supplier);

    NaruWorkspaceBuilder projectDirectory(NPath projectDirectory);

    /**
     * Resolves every declared profile and extension, loads them, and returns the
     * workspace. Profiles are resolved first and expand to their member extensions;
     * explicitly named extensions are then loaded on top.
     */
    NaruWorkspace build();
}
