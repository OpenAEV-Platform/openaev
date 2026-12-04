import { Button } from '@filigran/design-system';
import { DownloadCircleOutline } from 'mdi-material-ui';
import { QRCodeSVG } from 'qrcode.react';
import { type FunctionComponent } from 'react';

import { useFormatter } from '../../../components/i18n';

interface Props {
  baseUrl: string;
  tenantPrefix: string;
  token: string;
}

// Enrol an Android phone from the agents page: one QR to download the APK, one to configure and
// start the agent through the openaev-agent:// deep link. No command to type on the phone.
const AndroidEnrollment: FunctionComponent<Props> = ({ baseUrl, tenantPrefix, token }) => {
  const { t } = useFormatter();

  const apkUrl = `${baseUrl}${tenantPrefix}/agent/android/apk`;
  const enrollUrl = `openaev-agent://enroll?url=${encodeURIComponent(baseUrl)}&token=${encodeURIComponent(token)}`;

  const step = (index: number, title: string, caption: string, qrValue: string) => (
    <div style={{
      flex: 1,
      minWidth: 0,
      textAlign: 'center',
    }}
    >
      <h3 style={{ marginBottom: 8 }}>{`${index}. ${title}`}</h3>
      <p style={{ marginBottom: 16 }}>{caption}</p>
      {/* A QR needs a white quiet zone to stay scannable on a dark theme. */}
      <div style={{
        display: 'inline-block',
        padding: 12,
        background: '#ffffff',
        borderRadius: 8,
      }}
      >
        <QRCodeSVG value={qrValue} size={176} />
      </div>
    </div>
  );

  return (
    <div>
      <p style={{ marginBottom: 16 }}>
        {t('Scan the first QR code with the phone to install the agent, then the second one to enrol and start it. No command to type on the device.')}
      </p>
      <div style={{
        display: 'flex',
        gap: 24,
        flexWrap: 'wrap',
      }}
      >
        {step(1, t('Install'), t('Opens the APK download from this server.'), apkUrl)}
        {step(2, t('Enrol'), t('Configures the server URL and token, then starts the agent.'), enrollUrl)}
      </div>
      <div style={{
        display: 'flex',
        justifyContent: 'center',
        marginTop: 16,
      }}
      >
        <Button asChild priority="secondary" startIcon={<DownloadCircleOutline fontSize="small" />}>
          <a href={apkUrl}>{t('Download the APK')}</a>
        </Button>
      </div>
    </div>
  );
};

export default AndroidEnrollment;
