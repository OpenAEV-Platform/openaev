package io.openaev.rest.asset.endpoint.form;

import com.opencsv.bean.CsvBindByName;
import com.opencsv.bean.CsvBindByPosition;
import io.openaev.database.model.AssetCategory;
import io.openaev.database.model.AssetSubCategory;
import io.openaev.database.model.Endpoint;
import lombok.Data;

@Data
public class EndpointExportImport {

  public static final String COLUMN_NAME = "asset_name";
  public static final String COLUMN_DESCRIPTION = "asset_description";
  public static final String COLUMN_HOSTNAME = "asset_hostname";
  public static final String COLUMN_IPS = "asset_ips";
  public static final String COLUMN_PLATFORM = "endpoint_platform";
  public static final String COLUMN_ARCH = "endpoint_arch";
  public static final String COLUMN_MAC_ADDRESSES = "asset_mac_addresses";
  public static final String COLUMN_TAGS = "asset_tags";
  public static final String COLUMN_IS_EOL = "endpoint_is_eol";
  public static final String COLUMN_CATEGORY = "asset_category";
  public static final String COLUMN_SUBCATEGORY = "asset_subcategory";
  public static final String COLUMN_URL = "asset_url";
  public static final String COLUMN_INTERNET_FACING = "asset_internet_facing";
  public static final String COLUMN_MARKING_DEFINITIONS = "asset_marking_definitions";
  // Java field of the markings column, for opencsv ignore rules.
  public static final String FIELD_MARKING_DEFINITIONS = "markingDefinitions";

  @CsvBindByName(column = COLUMN_NAME, required = true)
  @CsvBindByPosition(position = 0)
  private String name;

  @CsvBindByName(column = COLUMN_DESCRIPTION, required = true)
  @CsvBindByPosition(position = 1)
  private String description;

  @CsvBindByName(column = COLUMN_HOSTNAME, required = true)
  @CsvBindByPosition(position = 2)
  private String hostname;

  @CsvBindByName(column = COLUMN_IPS, required = true)
  @CsvBindByPosition(position = 3)
  private String ips;

  @CsvBindByName(column = COLUMN_PLATFORM, required = true)
  @CsvBindByPosition(position = 4)
  private Endpoint.PLATFORM_TYPE platform;

  @CsvBindByName(column = COLUMN_ARCH, required = true)
  @CsvBindByPosition(position = 5)
  private Endpoint.PLATFORM_ARCH arch;

  @CsvBindByName(column = COLUMN_MAC_ADDRESSES, required = true)
  @CsvBindByPosition(position = 6)
  private String macAddresses;

  @CsvBindByName(column = COLUMN_TAGS, required = true)
  @CsvBindByPosition(position = 7)
  private String tags;

  @CsvBindByName(column = COLUMN_IS_EOL, required = true)
  @CsvBindByPosition(position = 8)
  private boolean isEol;

  // Classification columns, appended after the original nine and optional, so a file exported
  // before they existed still imports (its assets keep the default category).
  @CsvBindByName(column = COLUMN_CATEGORY)
  @CsvBindByPosition(position = 9)
  private AssetCategory category;

  @CsvBindByName(column = COLUMN_SUBCATEGORY)
  @CsvBindByPosition(position = 10)
  private AssetSubCategory subcategory;

  @CsvBindByName(column = COLUMN_URL)
  @CsvBindByPosition(position = 11)
  private String url;

  @CsvBindByName(column = COLUMN_INTERNET_FACING)
  @CsvBindByPosition(position = 12)
  private Boolean internetFacing;

  @CsvBindByName(column = COLUMN_MARKING_DEFINITIONS)
  @CsvBindByPosition(position = 13)
  private String markingDefinitions;
}
