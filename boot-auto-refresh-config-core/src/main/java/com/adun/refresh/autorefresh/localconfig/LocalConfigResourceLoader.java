package com.adun.refresh.autorefresh.localconfig;

import com.adun.refresh.autorefresh.domain.enums.LocalConfigErrorCode;
import com.adun.refresh.autorefresh.domain.exceptions.LocalConfigException;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 记录 Spring 实际访问的本地配置，并将开发环境的编译资源映射回源码资源。
 */
final class LocalConfigResourceLoader implements ResourceLoader {

    /** 应用原始资源加载器。 */
    private final ResourceLoader delegate;

    /** 已发现的编译资源目录与源码资源目录对应关系。 */
    private final List<ResourceDirectory> directories;

    /** 已访问的本地文件和目录，包括尚不存在的可选配置。 */
    private final Set<Path> watchedPaths = ConcurrentHashMap.newKeySet();

    /**
     * 发现当前类路径中可编辑的开发资源目录。
     *
     * @param delegate 应用资源加载器
     */
    LocalConfigResourceLoader(ResourceLoader delegate) {
        this.delegate = delegate;
        this.directories = discoverDirectories();
    }

    /**
     * 按 Spring 原有定位规则加载资源，并记录可监听的物理路径。
     *
     * @param location Spring 配置资源位置
     * @return 保持逻辑描述的资源
     */
    @Override
    public Resource getResource(String location) {
        Resource resource = delegate.getResource(location);
        if (location.startsWith(CLASSPATH_URL_PREFIX)) {
            resource = mapClassPathResource(resource, location.substring(CLASSPATH_URL_PREFIX.length()));
        }
        track(resource);
        return resource;
    }

    /**
     * 获取应用原有类加载器。
     *
     * @return 应用类加载器
     */
    @Override
    public ClassLoader getClassLoader() {
        return delegate.getClassLoader();
    }

    /**
     * 获取已经访问过的本地路径快照。
     *
     * @return 本地文件及目录路径
     */
    Set<Path> getWatchedPaths() {
        return new LinkedHashSet<>(watchedPaths);
    }

    /**
     * 将通配目录或导入配置解析出的实际文件纳入监听。
     *
     * @param resource Spring 实际加载的资源
     */
    void track(Resource resource) {
        try {
            // jar 内嵌资源没有独立物理文件，因此只监听能够取得本地文件的资源。
            Path path = resource.getFile().toPath().toAbsolutePath().normalize();
            watchedPaths.add(path);
        } catch (IOException ignored) {
            // jar、远程及其他非文件资源保持原始加载行为，不建立本地监听。
        }
    }

    /**
     * 将 Maven 或 Gradle 的类路径资源透明映射到源码目录。
     *
     * @param resource 原始类路径资源
     * @param relativePath 相对类路径位置
     * @return 开发资源映射，没有可用源码目录时返回原资源
     */
    private Resource mapClassPathResource(Resource resource, String relativePath) {
        String relative = relativePath.startsWith("/") ? relativePath.substring(1) : relativePath;
        // 已经存在的 jar 内嵌或其他非文件资源拥有既定类路径优先级，不能映射到其他模块源码。
        if (resource.exists() && !resource.isFile()) {
            return resource;
        }
        try {
            Path loaded = resource.getFile().toPath().toAbsolutePath().normalize();
            for (ResourceDirectory directory : directories) {
                if (loaded.startsWith(directory.compiled)) {
                    Path source = directory.source.resolve(directory.compiled.relativize(loaded)).normalize();
                    return new SourceResource(resource, new FileSystemResource(source));
                }
            }
            // 已经存在于其他类路径位置的文件必须保留原来的类路径优先级。
            return resource;
        } catch (IOException ignored) {
            // 新增的配置尚未编译进 classes，需要从源码目录直接发现。
        }
        for (ResourceDirectory directory : directories) {
            Path source = directory.source.resolve(relative).normalize();
            if (source.startsWith(directory.source) && Files.exists(source)) {
                return new SourceResource(resource, new FileSystemResource(source));
            }
        }
        if (!directories.isEmpty()) {
            Path source = directories.get(0).source.resolve(relative).normalize();
            if (source.startsWith(directories.get(0).source)) {
                return new SourceResource(resource, new FileSystemResource(source));
            }
        }
        return resource;
    }

    /**
     * 枚举应用类路径中的 Maven 与 Gradle 主资源目录。
     *
     * @return 编译目录与源码目录映射
     */
    private List<ResourceDirectory> discoverDirectories() {
        List<ResourceDirectory> result = new ArrayList<>();
        try {
            Enumeration<URL> roots = getClassLoader().getResources("");
            while (roots.hasMoreElements()) {
                URL root = roots.nextElement();
                if (!"file".equals(root.getProtocol())) {
                    continue;
                }
                Path compiled = Paths.get(root.toURI()).toAbsolutePath().normalize();
                String normalized = compiled.toString().replace('\\', '/');
                Path module = null;
                if (normalized.endsWith("/target/classes")) {
                    module = compiled.getParent().getParent();
                } else if (normalized.endsWith("/build/resources/main")) {
                    module = compiled.getParent().getParent().getParent();
                }
                if (module != null) {
                    Path source = module.resolve("src/main/resources");
                    if (Files.isDirectory(source)) {
                        result.add(new ResourceDirectory(compiled, source));
                    }
                }
            }
        } catch (Exception exception) {
            throw new LocalConfigException(LocalConfigErrorCode.RESOURCE_DISCOVERY_FAILED, exception);
        }
        return Collections.unmodifiableList(result);
    }

    /**
     * 一组编译资源与源码资源的目录映射。
     */
    private static final class ResourceDirectory {

        /** 运行时类路径目录。 */
        private final Path compiled;

        /** 可以直接保存的源码资源目录。 */
        private final Path source;

        /**
         * 保存开发资源目录映射。
         *
         * @param compiled 编译资源目录
         * @param source 源码资源目录
         */
        private ResourceDirectory(Path compiled, Path source) {
            this.compiled = compiled;
            this.source = source;
        }
    }

    /**
     * 保留 classpath 属性源名称，实际从源码文件读取的资源。
     */
    private final class SourceResource extends AbstractResource {

        /** 决定 Spring 属性源逻辑名称的原始资源。 */
        private final Resource logical;

        /** 实际读取和监听的源码文件资源。 */
        private final Resource physical;

        /**
         * 创建逻辑位置与物理读取位置分离的资源。
         *
         * @param logical 原类路径资源
         * @param physical 源码资源
         */
        private SourceResource(Resource logical, Resource physical) {
            this.logical = logical;
            this.physical = physical;
        }

        /** 获取源码资源输入流。 */
        @Override
        public InputStream getInputStream() throws IOException {
            return physical.getInputStream();
        }

        /** 返回原有类路径描述以保持属性源名称稳定。 */
        @Override
        public String getDescription() {
            return logical.getDescription();
        }

        /** 只判断源码文件是否存在，删除后不回落旧的编译资源。 */
        @Override
        public boolean exists() {
            return physical.exists();
        }

        /** 判断源码文件是否可读取。 */
        @Override
        public boolean isReadable() {
            return physical.isReadable();
        }

        /** 标记当前资源拥有独立的本地文件。 */
        @Override
        public boolean isFile() {
            return true;
        }

        /** 获取实际源码资源的文件地址。 */
        @Override
        public URL getURL() throws IOException {
            return physical.getURL();
        }

        /** 获取实际源码资源的统一资源标识。 */
        @Override
        public URI getURI() throws IOException {
            return physical.getURI();
        }

        /** 获取供目录监听使用的源码文件。 */
        @Override
        public File getFile() throws IOException {
            return physical.getFile();
        }

        /** 获取源码配置文件名。 */
        @Override
        public String getFilename() {
            return physical.getFilename();
        }

        /** 获取源码文件的最后修改时间。 */
        @Override
        public long lastModified() throws IOException {
            return physical.lastModified();
        }

        /** 获取源码文件长度。 */
        @Override
        public long contentLength() throws IOException {
            return physical.contentLength();
        }

        /**
         * 同时保持相对资源的逻辑位置与源码位置。
         *
         * @param relativePath 相对路径
         * @return 相对源码资源
         */
        @Override
        public Resource createRelative(String relativePath) throws IOException {
            Resource relative = new SourceResource(logical.createRelative(relativePath),
                    physical.createRelative(relativePath));
            track(relative);
            return relative;
        }
    }
}
