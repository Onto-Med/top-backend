package care.smith.top.backend.util;

import org.testcontainers.images.ImagePullPolicy;
import org.testcontainers.utility.DockerImageName;

/** Opt in with TESTCONTAINERS_PULL_POLICY to prohibit all image pulls, including helper images. */
public class NeverPullPolicy implements ImagePullPolicy {
  @Override
  public boolean shouldPull(DockerImageName imageName) {
    return false;
  }
}
