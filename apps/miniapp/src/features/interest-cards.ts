import { channelNames } from './recommendation';

// Bundled thumbnails use CC0 photos from the v2 scene catalog, named by scene key.
const covers: Record<string, string> = {
    HIKING: 'ALPINE_MEADOW', STREET: 'NEON', HERITAGE: 'CANAL_TOWN',
    DAILY: 'VINTAGE_CAFE', NATURE: 'GINKGO', TRAVEL: 'OBSERVATION',
    COAST: 'PALM_COVE', SPORT: 'BASKET', STUDIO: 'WHITE_STUDIO'
};

export const interestCards = Object.entries(channelNames).map(([code, label]) => ({
    code, label, cover: '/assets/interest-welcome/' + covers[code] + '.jpg'
}));
