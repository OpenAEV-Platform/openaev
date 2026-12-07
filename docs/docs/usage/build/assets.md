# Assets

The Assets section lets you manage and organize the entities targeted for testing and Simulation.

Navigate to **Assets** in the left menu to see all Asset pages. The section opens on the Endpoints page by default.

From the Assets section, you can access the following pages:

- `Endpoints`: Individual entities, representing any object or terminal that can be connected to a network.
- `Asset groups`: Group of asset allowing you to organize endpoints into logical groups based on various filters applied
  by the user.
- `Security platforms`
{%- if feature_visible("CREDENTIAL_ASSET") %}
- `Credentials`: Secrets your Injects use to authenticate against their targets. See [Credentials](credentials.md).
{%- endif %}

## Endpoints

Endpoints encompass devices and systems that connect to a network, serving as the foundation for interaction with
OpenAEV.

The list of endpoints continues to grow with the changing landscape of networked technologies and the increasing
interconnectivity of digital ecosystems. Below is a non-exhaustive list of terminal categories:

- **Computers**: This category encompasses a wide range of computing devices, including desktops, laptops, and servers
  deployed within organizational networks.
- **Mobile devices**: Smartphones and tablets represent another prominent category of endpoints, providing users with
  mobile access to network resources and services.
- **Workstations**: Workstations refer to terminals or dedicated machines utilized by individuals or groups to perform
  specific tasks or access networked resources. These systems are typically tailored to meet specific operational
  requirements and may include specialized software or configurations.
- **IoT devices**: The Internet of Things (IoT) encompasses a diverse array of interconnected devices and sensors. IoT
  endpoints include smart thermostats, cameras, environmental sensors, smart watches, and health tracking devices, among
  others.

The Endpoints page lists all Endpoints imported in your platform. Click on any Endpoint to view and manage its details.

!!! note

    OpenAEV marks an endpoint as inactive if none of its agents have communicated within one hour.

![Example of list of Assets](assets/assets_list.png)

By clicking on an endpoint, you will be able to access and manage its details:

![Overview endpoint](assets/overview_endpoint.png)

**Endpoint information panel**

| Attribute           | Meaning                                                                                                                                                                                                                                                                                                                                                             | Automatically updated by agent          |
|---------------------|---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------|-----------------------------------------|
| **Name**            | Hostname by default, otherwise a name provided by the user                                                                                                                                                                                                                                                                                                          | No (default at the beginning: hostname) |
| **Description**     | Used to point details out                                                                                                                                                                                                                                                                                                                                           | No                                      | 
| **Hostname**        | The hostname must conform to the rules from RFC 1034 section 3. The field supports FQDNs (Fully Qualified Domain Names).                                                                                                                                                                                                                                                           | Yes                                     |
| **Seen IP address** | Remote IP address of the client coming to the server                                                                                                                                                                                                                                                                                                                | Yes                                     |
| **Platform**        | OS (Windows, MacOS,...)                                                                                                                                                                                                                                                                                                                                             | Yes                                     |
| **End of life**     | Manually flag assets that are in end of life, that way you will know which of your assets<br/>need to be replaced when some vulnerabilities are found, the machine will be deleted or will be replaced by a new one.<br/>Example: My Cisco router is End of life and I want to see if it's vulnerable to CVE to replace it and see which assets need to be replaced | No                                      |
| **Architecture**    | Architecture (arm64 or x86_64)                                                                                                                                                                                                                                                                                                                                      | Yes                                     |
| **IP addresses**    | All IP addresses detected                                                                                                                                                                                                                                                                                                                                           | Yes*                                    |
| **MAC addresses**   | All MAC addresses detected                                                                                                                                                                                                                                                                                                                                          | Yes*                                    |
| **Tags**            | OpenAEV tags to identify your machine                                                                                                                                                                                                                                                                                                                               | No                                      |

*You can manually add or remove IP and MAC addresses, but addresses reported by agents are always upserted.

To register new endpoints, you will need to install an agent. You can find detailed instructions on the [agent installation page](../../integrations/agents/openaev-agent.md).

**Agents panel**

| Attribute       | Meaning                                                                             |
|-----------------|-------------------------------------------------------------------------------------|
| **Name**        | Local user account on the endpoint that executes the agent process                  | 
| **Executor**    | Agent type (OpenAEV, Crowdstrike, Tanium, SentinelOne, Palo Alto Cortex, Microsoft Defender for Endpoint or Caldera) | 
| **Privilege**   | Local account's privileges on the endpoint (admin, or standard user)                | 
| **Deployment**  | Installation type (Service or Session)                                              |
| **Status**      | Active or Inactive (threshold: 1 hour)                                              | 
| **Last seen**   | Last seen it has been pinged                                                        | 

!!! note

    The register rule to know for the endpoint/agent create/update is the following:

    - The identifier for an endpoint is its mac addresses (except for Caldera agent, which is the hostname and ip addresses).
    - The identifier for an agent is its own "key" (endpoint, agent name, executor, privilege and deployment).

## Agentless endpoints

In environments where agents cannot be deployed, or when working with theoretical Scenarios or sensitive systems, you can manually create Endpoints. Manually created Endpoints have the **Agentless** status.

![Endpoints list with agentless](assets/agentless_list.png)

You can create agentless Endpoints in two ways:

- Use the form : the user clicks on the **+** sign, then a drawer opens with the appropriate form
  ![Endpoints creation with form](assets/agentless_creation.png)
- Import via a csv file : the user clicks on the appropriate icon, then selects a csv file and the endpoints are created

!!! note

    Buttons for import and export of endpoints are available at the top of the list. The csv for the import must have 
    the following columns: name, description, hostname, ips, platform, arch, macAddresses and tags, then optionally
    category, subcategory, url, internet facing and markings (`asset_marking_definitions`). The exported csv 
    has the same columns; the markings column is only there when markings are enabled. Export is a good way to
    visualize the correct format of the columns for the import.

### Import endpoints with their markings

When markings are enabled, the export writes the markings of each endpoint (type, definition, color and order), and
the import gives each imported endpoint the markings of its row. This is how you move endpoints from one tenant or
platform to another without losing who may see them.

- A marking the tenant already has, with the same type, definition, color and order, is reused.
- A marking the tenant does not have is created, if you can manage marking definitions. The import report lists the
  markings it created.
- An endpoint is never imported without its markings. It is skipped, and listed in the import report with the reason,
  when one of its markings:
    - exists in the tenant with another order or color (nothing existing is changed),
    - is above the highest order you hold for its type, or would leave you unable to see the endpoint,
    - would have to be created and you cannot manage marking definitions,
    - or when you cannot assign markings at all.

The report offers to download the skipped rows. Fix them in that file, for example align the order of a marking with
the one of the tenant, and import it again: the rows already imported are not in it.

A file with markings is refused when markings are disabled, so that no endpoint is imported without them.


## Asset groups

Asset groups serve as a mechanism for organizing and grouping related Endpoints. These groups are constructed based on
filters that define the criteria for inclusion, allowing administrators to segment and categorize Endpoints based on
common characteristics or attributes.

When creating a new asset group, administrators have the flexibility to specify the filters that will delineate the
group's membership. A rule can filter on tags, name, description, external reference, category, subcategory,
criticality, status, internet-facing, cloud provider, cloud region, cloud native type, hostname, IP addresses, seen IP,
MAC addresses, URL, platform and architecture. For example, a rule on the tag `Workplace` gathers every endpoint
tagged `Workplace`.

![Example of a Group configuration](assets/assetsgroup_creation.png)

## Asset links

A link records how two Assets relate, so the [exploration graph](../run-and-evaluate/exploration-graph.md) can
follow it as a **Linked to** edge. Example: a web server depends on a domain controller.

The **Linked assets** section of an Asset's overview lists its links in both directions. Click **Manage links** to add
or remove one: pick the link type, then the linked Asset, searched by name in the whole inventory.

| Link type | Meaning, read from the Asset to the linked Asset |
|:----------|:--------------------------------------------------|
| **Connects to** | Reaches the linked Asset over the network |
| **Depends on** | Needs the linked Asset to work |
| **Hosts** | Runs the linked Asset on its own hardware or hypervisor |
| **Logged on** | Has a user session open on the linked Asset |
| **Runs on** | Is installed and executed on the linked Asset |
| **Uses** | Calls a service the linked Asset provides |

An Asset can only be linked to another Asset of the same Tenant. Seeing the links needs the right to read the Asset,
changing them the right to manage it. Deleting an Asset deletes its links.

The Asset page also has a **Graph** tab that shows the Asset and its neighbours, and an **Explore in graph** button
that opens the full graph focused on it.

## Security platforms

Some integrations in OpenAEV are connected to your security platforms, such as Microsoft Sentinel, Microsoft Defender,
etc., and can be viewed on this screen.

OpenAEV strives to support as many integrations as possible with the most popular tools on the market. However, if your
security platform integration is not yet available, you can create it manually here.

![Security platforms](assets/security-platforms.png)

## What's next?

- [OpenAEV Agent](../../integrations/agents/openaev-agent.md) -- Install agents on your endpoints
- [Scenarios](scenario/scenario.md) -- Use your Assets in Scenarios
- [Injects](../run-and-evaluate/injects/inject-overview.md) -- Target Assets with Injects
- [People](people.md) -- Manage Players and Teams
{%- if feature_visible("CREDENTIAL_ASSET") %}
- [Credentials](credentials.md) -- Store the secrets your Injects authenticate with
{%- endif %}
- [Exploration graph](../run-and-evaluate/exploration-graph.md) -- Follow how your Assets connect
