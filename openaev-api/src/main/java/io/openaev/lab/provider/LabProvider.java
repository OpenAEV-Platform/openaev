package io.openaev.lab.provider;

import io.openaev.database.model.Endpoint;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Creates, drives and deletes the VMs of a lab run. Every VM is created from a cloud image, never
 * cloned: a clone keeps the machine id, and its agent would merge with the original's endpoint.
 * Every method throws {@link LabProviderException} when the provider fails.
 */
public interface LabProvider {

  /** Stored on the lab run, to delete its VMs with the provider that created them. */
  String name();

  /**
   * Why the platform's machine cannot create VMs (not installed, unsupported system); empty if it
   * can.
   */
  Optional<String> unavailableReason();

  /** The platforms its VMs run: a lab run creates one VM per platform of the payload among them. */
  Set<Endpoint.PLATFORM_TYPE> platforms();

  /** Creates the VMs in parallel; each one's hostname is its name. */
  void create(List<String> names);

  /**
   * Runs the source's setup inside the VM, turning the blank Ubuntu into the vulnerable target the
   * marketplace entry stands for (for a Vulhub entry: install Docker, fetch the pinned compose
   * file, {@code docker compose up}). The script is built by the platform from its template
   * catalog, never sent by a client.
   */
  void provision(String name, String script);

  /**
   * Installs the OpenAEV agent in the VM with the installer the platform generates. The only thing
   * the platform runs in a lab VM itself: the test then reaches the VM through its agent.
   */
  void installAgent(String name, String installer);

  void delete(String name);

  /** The VMs whose name starts with the prefix, to find the ones a crash left behind. */
  List<String> list(String prefix);
}
