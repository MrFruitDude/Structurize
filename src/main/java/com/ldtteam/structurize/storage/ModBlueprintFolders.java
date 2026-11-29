package com.ldtteam.structurize.storage;

import com.ldtteam.structurize.api.util.Log;
import net.neoforged.neoforgespi.language.IModInfo;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.nio.file.FileSystem;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static com.ldtteam.structurize.api.util.constant.Constants.BLUEPRINT_FOLDER;

/**
 * Finds a mod's built-in structure pack folder ({@code blueprints/<modid>}).
 * <p>
 * Since FML 12 a mod's content roots are folders in a dev run but the jar FILE itself for a packaged mod, so the folder
 * must be resolved inside the jar's zip file system there. Only jars that supply a structure pack folder stay open for
 * lazy reads. The client and server loaders share these file systems.
 */
public final class ModBlueprintFolders
{
    private static final Map<Path, FileSystem> JAR_FILE_SYSTEMS = new ConcurrentHashMap<>();

    private ModBlueprintFolders()
    {
    }

    /**
     * @param mod the mod
     * @return its {@code blueprints/<modid>} folder, or null if it ships none.
     */
    @Nullable
    public static Path find(final IModInfo mod)
    {
        return find(mod.getOwningFile().getFile().getContents().getContentRoots(), mod.getModId());
    }

    /**
     * @param contentRoots the mod file's content roots (folders or jar files)
     * @param modId        the mod id
     * @return the first {@code blueprints/<modid>} folder found, or null.
     */
    @Nullable
    public static Path find(final Collection<Path> contentRoots, final String modId)
    {
        for (final Path root : contentRoots)
        {
            final Path folder = Files.isRegularFile(root) ? findInJar(root, modId) : packFolder(root, modId);
            if (folder != null && Files.isDirectory(folder))
            {
                return folder;
            }
        }
        return null;
    }

    private static Path packFolder(final Path root, final String modId)
    {
        return root.resolve(BLUEPRINT_FOLDER).resolve(modId);
    }

    @Nullable
    private static Path findInJar(final Path jar, final String modId)
    {
        final FileSystem fs = JAR_FILE_SYSTEMS.computeIfAbsent(jar.toAbsolutePath().normalize(), path -> {
            try
            {
                final FileSystem opened = FileSystems.newFileSystem(path);
                boolean retained = false;
                try
                {
                    retained = Files.isDirectory(packFolder(opened.getPath("/"), modId));
                    return retained ? opened : null;
                }
                finally
                {
                    if (!retained)
                    {
                        opened.close();
                    }
                }
            }
            catch (final IOException | RuntimeException e)
            {
                Log.getLogger().warn("Could not open mod file to look for structure packs: " + path, e);
                return null;
            }
        });
        return fs == null ? null : packFolder(fs.getPath("/"), modId);
    }
}
