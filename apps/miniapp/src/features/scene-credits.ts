import type { CatalogItem } from './catalog';

function photo(title: string, author: string, version: '2.0' | '4.0', url: string) {
    return { title, author, url, license: 'CC BY ' + version, licenseUrl: 'https://creativecommons.org/licenses/by/' + version + '/' };
}

// The v2 source register is checked by catalog-display.test.mjs. Keep credits out of catalog presets.
const credits = new Map([
    ['BAMBOO_PAVILION', photo('180516 152502 Huntington Botanical Gdn -The Garden of Flowing Fragrance 流芳園, Pavilion of the Three Friends (plum blossoms, bamboo and pine).jpg', 'cultivar413', '2.0',
        'https://commons.wikimedia.org/wiki/File:180516_152502_Huntington_Botanical_Gdn_-The_Garden_of_Flowing_Fragrance_%E6%B5%81%E8%8A%B3%E5%9C%92%2C_Pavilion_of_the_Three_Friends_%28plum_blossoms%2C_bamboo_and_pine%29.jpg')],
    ['CLOUD_DECK', photo('武功山的云海', 'Leeinm', '4.0',
        'https://commons.wikimedia.org/wiki/File:%E6%AD%A6%E5%8A%9F%E5%B1%B1%E7%9A%84%E4%BA%91%E6%B5%B7.jpg')],
    ['COTTON', photo('Wakayama\'s pampas grass field', 'Raita Futo', '2.0',
        'https://commons.wikimedia.org/wiki/File:Wakayama%27s_pampas_grass_field_%2851928794857%29.jpg')],
    ['DUNHUANG', photo('Crescent Lake (41853077232)', 'David Stanley from Nanaimo, Canada', '2.0',
        'https://commons.wikimedia.org/wiki/File:Crescent_Lake_%2841853077232%29.jpg')],
    ['ENTRYWAY', photo('Sliding door wardrobe, bedroom, interior design, furniture.jpg', 'Oolibka', '4.0',
        'https://commons.wikimedia.org/wiki/File:Sliding_door_wardrobe%2C_bedroom%2C_interior_design%2C_furniture.jpg')],
    ['FORD', photo('Stepping stones over stream, Chelwood Vachery', 'Tim Sheerman-Chase', '2.0',
        'https://commons.wikimedia.org/wiki/File:Stepping_stones_over_stream%2C_Chelwood_Vachery.jpg')],
    ['HUI_VILLAGE', photo('Hongcun village in China.jpg', 'Tom Thai', '2.0',
        'https://commons.wikimedia.org/wiki/File:Hongcun_village_in_China.jpg')],
    ['PALACE_LANE', photo('成都武侯祠 红墙竹影.jpg', 'JianEn Yu', '2.0',
        'https://commons.wikimedia.org/wiki/File:%E6%88%90%E9%83%BD%E6%AD%A6%E4%BE%AF%E7%A5%A0_%E7%BA%A2%E5%A2%99%E7%AB%B9%E5%BD%B1.jpg')],
    ['SIGUNIANG', photo('四姑娘山景区 Mount Siguniang Scenic Area 18', 'George N', '2.0',
        'https://commons.wikimedia.org/wiki/File:%E5%9B%9B%E5%A7%91%E5%A8%98%E5%B1%B1%E6%99%AF%E5%8C%BA_Mount_Siguniang_Scenic_Area_18.jpg')],
    ['SUBWAY', photo('Metro Rondo ONZ - wejście nocą.jpg', 'LoMit', '4.0',
        'https://commons.wikimedia.org/wiki/File:Metro_Rondo_ONZ_-_wej%C5%9Bcie_noc%C4%85.jpg')],
]);

export function scenePhotoCredit(item: CatalogItem) {
    if (item.kind !== 'SCENE' || item.version !== 'v2' || !item.image?.url) return null;
    return credits.get(item.key) ?? null;
}
